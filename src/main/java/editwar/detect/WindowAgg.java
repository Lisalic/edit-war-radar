package editwar.detect;

import editwar.model.Alert;
import editwar.model.RevertEvent;
import org.apache.kafka.streams.kstream.Window;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Aggregate over one sliding window, for either rule. For the pair rule, users[0] < users[1]
 * lexicographically and aToB counts users[0] reverting users[1].
 */
public class WindowAgg {
    /** Revisions listed with an alert; the count goes on. */
    private static final int MAX_EVIDENCE = 50;

    public String wiki;
    public String domain;
    public long pageId;
    public String title;
    public int ns;
    public String a;              // pair rule: lexicographically smaller user; 3RR: the reverter
    public String b;
    public int count;
    public int aToB;
    public int bToA;
    public long firstTs = Long.MAX_VALUE;
    public long lastTs;
    public long triggerRevId;
    public long triggerTs;
    public long triggerIngestMs;
    public boolean anon;
    public TreeSet<String> others = new TreeSet<>();     // 3RR: users reverted
    public TreeMap<String, Integer> methods = new TreeMap<>();
    public List<Long> revIds = new ArrayList<>();
    public TreeSet<Long> seenRevIds = new TreeSet<>(); // full de-dup set, separate from capped evidence

    public WindowAgg() {}

    public WindowAgg addPair(RevertEvent e) {
        WindowAgg n = copyMeta(e);
        n.a = e.firstOfPair();
        n.b = e.secondOfPair();
        // Page-history backfill can re-emit a revert that was already counted from the live stream.
        if (!seenRevIds.contains(e.revId())) {
            if (e.reverter().equals(n.a)) n.aToB++;
            else n.bToA++;
        }
        return n;
    }

    public WindowAgg addReverter(RevertEvent e) {
        WindowAgg n = copyMeta(e);
        n.a = e.reverter();
        n.others.add(e.reverted());
        return n;
    }

    private WindowAgg copyMeta(RevertEvent e) {
        WindowAgg n = new WindowAgg();
        n.count = count;
        n.aToB = aToB;
        n.bToA = bToA;
        n.firstTs = firstTs;
        n.lastTs = lastTs;
        n.anon = anon;
        n.others = new TreeSet<>(others);
        n.methods = new TreeMap<>(methods);
        n.revIds = new ArrayList<>(revIds);
        n.seenRevIds = new TreeSet<>(seenRevIds);
        n.wiki = e.wiki();
        n.domain = e.domain();
        n.pageId = e.pageId();
        n.title = e.title();
        n.ns = e.ns();
        // one reverting revision can produce several RevertEvents (one per reverted user); count it once
        boolean newRev = n.seenRevIds.add(e.revId());
        if (newRev) {
            n.count++;
            if (n.revIds.size() < MAX_EVIDENCE) n.revIds.add(e.revId());
            n.methods.merge(e.method(), 1, Integer::sum);
        }
        n.firstTs = Math.min(n.firstTs, e.ts());
        n.lastTs = Math.max(n.lastTs, e.ts());
        n.anon |= e.reverterAnon() || e.revertedAnon();
        n.triggerRevId = newRev ? e.revId() : triggerRevId;
        n.triggerTs = newRev ? e.ts() : triggerTs;
        n.triggerIngestMs = newRev ? e.ingestMs() : triggerIngestMs;
        return n;
    }

    public boolean isMutualWar(int minReverts) {
        return aToB >= 1 && bToA >= 1 && aToB + bToA >= minReverts;
    }

    public Alert toAlert(String rule, Window w) {
        List<String> users = new ArrayList<>();
        users.add(a);
        if (b != null) users.add(b);
        else for (String o : others) if (!users.contains(o)) users.add(o);
        int n = Alert.MUTUAL_REVERT.equals(rule) ? aToB + bToA : count;
        String url = domain == null ? null
                : "https://" + domain + "/w/index.php?curid=" + pageId + "&action=history";
        return new Alert(null, n, rule, wiki, domain, pageId, title, ns, users, n, aToB, bToA,
                w.start(), w.end(), firstTs, lastTs, triggerRevId, triggerTs, triggerIngestMs, 0L,
                anon, methods, revIds, url);
    }
}
