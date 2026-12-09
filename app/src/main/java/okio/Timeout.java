package okio;

/** okio 垫片：Timeout。签名存在即可。 */
public class Timeout {
    public Timeout timeout(long nanos) { return this; }
    public long timeoutNanos() { return 0L; }
    public boolean hasDeadline() { return false; }
    public long deadlineNanoTime() { return 0L; }
    public Timeout deadlineNanoTime(long deadlineNanoTime) { return this; }
    public Timeout clearTimeout() { return this; }
    public Timeout clearDeadline() { return this; }
    public void throwIfReached() {}
}
