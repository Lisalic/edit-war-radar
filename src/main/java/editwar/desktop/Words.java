package editwar.desktop;

import editwar.radar.Board;
import editwar.radar.Radar;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.regex.Pattern;

/** Plain-language text for the window; no JavaFX, so it can be tested. */
final class Words {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
    private static final int MAX_SUMMARY = 170;
    private static final Pattern SECTION = Pattern.compile("/\\*\\s*(.*?)\\s*\\*/");
    private static final Pattern PIPED = Pattern.compile("\\[\\[[^\\]|]*\\|([^\\]]*)\\]\\]");
    private static final Pattern PLAIN = Pattern.compile("\\[\\[:?([^\\]|]*)\\]\\]");

    /** Unicode's marks for text embedded in a line that may run the other way. */
    private static final String LTR = "\u202a", RTL = "\u202b", END = "\u202c";

    private Words() {}

    static String language(String domain) {
        String code = domain == null ? "" : domain.replaceFirst("\\.wikipedia\\.org$", "");
        if (code.equals("simple")) return "Simple English";
        String name = Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH);
        return name.isBlank() ? code : name;
    }

    static String clock(long ms) { return CLOCK.format(Instant.ofEpochMilli(ms)); }

    static String ago(long ms) {
        long s = Math.max(0, ms / 1000);
        if (s < 10) return "just now";
        if (s < 60) return s + " s ago";
        if (s < 3600) return s / 60 + " min ago";
        return s / 3600 + " h " + s % 3600 / 60 + " min ago";
    }

    static String span(long ms) {
        long min = Math.max(1, Math.round(ms / 60_000.0));
        if (min < 60) return min + (min == 1 ? " minute" : " minutes");
        long h = min / 60, m = min % 60;
        return h + (h == 1 ? " hour" : " hours") + (m == 0 ? "" : " " + m + " min");
    }

    static String times(int n) {
        return n == 1 ? "once" : n == 2 ? "twice" : n + " times";
    }

    /** Hebrew and Arabic text marked as running from right to left, also inside an English line. */
    static String directed(String s) {
        for (int i = 0; s != null && i < s.length(); i += Character.charCount(s.codePointAt(i))) {
            switch (Character.getDirectionality(s.codePointAt(i))) {
                case Character.DIRECTIONALITY_LEFT_TO_RIGHT, Character.DIRECTIONALITY_LEFT_TO_RIGHT_EMBEDDING,
                     Character.DIRECTIONALITY_RIGHT_TO_LEFT_EMBEDDING -> { return s; }
                case Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> {
                    return RTL + s + END;
                }
                default -> { }
            }
        }
        return s;
    }

    static boolean hasRightToLeft(String s) {
        return s != null && s.codePoints().anyMatch(c -> Character.getDirectionality(c) == Character.DIRECTIONALITY_RIGHT_TO_LEFT
                || Character.getDirectionality(c) == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC);
    }

    /** An English line that may begin with a Hebrew or Arabic name. */
    static String leftToRight(String s) { return s.startsWith(RTL) ? LTR + s + END : s; }

    /** Short line under a title in the list. */
    static String who(Board.Card c) {
        if (c.mutual()) return leftToRight(directed(c.userA()) + " vs " + directed(c.userB()));
        int n = c.others().size();
        return leftToRight(directed(c.userA()) + " undoing " + (n == 1 ? directed(c.others().get(0)) : n + " editors"));
    }

    /** How many undos the main dispute has, and over how long. */
    static String sentence(Board.Card c) {
        long first = Long.MAX_VALUE, last = 0;
        for (Board.Act a : c.acts()) {
            if (!belongs(c, a)) continue;
            first = Math.min(first, a.ts());
            last = Math.max(last, a.ts());
        }
        return c.count() + (c.count() == 1 ? " undo" : " undos") + (last > first ? " in " + span(last - first) : "");
    }

    /** Whether a revert is part of the main dispute shown for this article. */
    static boolean belongs(Board.Card c, Board.Act a) {
        if (!c.mutual()) return a.reverter().equals(c.userA());
        return (a.reverter().equals(c.userA()) && a.reverted().contains(c.userB()))
                || (a.reverter().equals(c.userB()) && a.reverted().contains(c.userA()));
    }

    static String summary(String raw) {
        if (raw == null) return "";
        String s = SECTION.matcher(raw).replaceAll("$1: ");
        s = PIPED.matcher(s).replaceAll("$1");
        s = PLAIN.matcher(s).replaceAll("$1");
        s = s.replaceAll("\\s+", " ").replaceAll(":\\s*$", "").trim();
        return s.length() > MAX_SUMMARY ? s.substring(0, MAX_SUMMARY) + "…" : s;
    }

    /** The words at the top of the window. */
    record Status(String pill, String note, String tone) {}

    /** @param skipping the app has just given up on a backlog and is reconnecting at the newest edits */
    static Status status(Radar.Snapshot snap, boolean skipping) {
        String text, note, tone;
        switch (snap.link()) {
            case LIVE -> {
                text = "Live";
                tone = "live";
                note = throughput(snap);
            }
            case CATCHING_UP -> {
                tone = "wait";
                text = skipping ? "Skipping ahead" : "Behind";
                note = skipping ? "Some edits may be missing" : throughput(snap);
            }
            case RECONNECTING -> {
                boolean offline = "No connection to Wikimedia".equals(snap.detail());
                text = offline ? "Offline" : "Reconnecting";
                tone = "wait";
                boolean stale = snap.events() > 0 || !snap.cards().isEmpty();
                String why = offline || snap.detail() == null || snap.detail().equals("Connection lost") ? "" : snap.detail();
                note = why + (stale ? (why.isEmpty() ? "" : "  ·  ") + "List not updating" : "");
            }
            case RECORDING, FINISHED -> {
                text = "Not live";
                tone = "wait";
                note = snap.link() == Radar.Link.RECORDING ? "Playing…" : "Finished";
            }
            case FAILED -> {
                text = "Problem";
                tone = "wait";
                note = "Recording only partly readable";
            }
            default -> {
                text = "Connecting";
                tone = "wait";
                note = snap.detail() == null ? "" : snap.detail();
            }
        }
        return new Status(text, note, tone);
    }

    private static String throughput(Radar.Snapshot snap) {
        return snap.edits() < 10 ? "" : String.format(Locale.US, "%.0f edits/s · %,d total", snap.editsPerSec(), snap.edits());
    }

    /** Whether the window should still say it is skipping: from the skip until the backlog is gone from the figures. */
    static boolean skipping(boolean was, boolean newSkip, Radar.Link link) {
        return (was || newSkip) && link == Radar.Link.CATCHING_UP;
    }

    /** Shown where the list would be, when it is empty. */
    static String placeholder(Radar.Snapshot snap, boolean recording, boolean filtered) {
        return filtered ? "No matches"
                : recording ? snap.link() == Radar.Link.RECORDING ? "No edit wars yet" : "No edit wars found"
                : snap.link() == Radar.Link.LIVE || snap.link() == Radar.Link.CATCHING_UP ? "No edit wars yet" : "";
    }

    static String pageUrl(Board.Card c) { return "https://" + c.domain() + "/w/index.php?curid=" + c.pageId(); }

    static String historyUrl(Board.Card c) { return pageUrl(c) + "&action=history"; }

    static String talkUrl(Board.Card c) {
        String t = c.title();
        if (c.ns() != 0) return pageUrl(c);
        return "https://" + c.domain() + "/w/index.php?title=" + URLEncoder.encode("Talk:" + t, StandardCharsets.UTF_8);
    }

    static String diffUrl(String domain, long rev) { return "https://" + domain + "/w/index.php?diff=" + rev + "&oldid=prev"; }
}
