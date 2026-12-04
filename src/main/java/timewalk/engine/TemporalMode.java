package timewalk.engine;

public enum TemporalMode {
    NORMAL,
    STOPPED,
    SLOWED,
    REWINDING,
    ACCELERATED,
    PREPARING_REWIND;

    public boolean rewindSession() {
        return this == PREPARING_REWIND || this == REWINDING;
    }
}
