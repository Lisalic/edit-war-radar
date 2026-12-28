package editwar.radar;

/** A stretch of time the stream skipped on one wiki. Its start moves forward as it is filled. */
public final class Gap {
    public long from;
    public long to;

    public Gap() {}

    Gap(long from, long to) {
        this.from = from;
        this.to = to;
    }
}
