package cn.djlife.journal;

public final class DailyEventSource {
    private DailyEventSource() {}

    public static final String FIELDS = "d.*,COALESCE(c.revision,j.revision) AS source_current_revision,"+
        "CASE WHEN d.source_journal_id IS NOT NULL THEN CASE WHEN j.id IS NULL OR j.deleted_at IS NOT NULL THEN 'deleted' WHEN d.source_journal_revision=j.revision THEN 'current' ELSE 'changed' END " +
        "WHEN d.source_capture_id IS NULL THEN 'none' " +
        "WHEN c.id IS NULL OR c.deleted_at IS NOT NULL THEN 'deleted' " +
        "WHEN d.source_capture_revision IS NULL THEN 'untracked' " +
        "WHEN d.source_capture_revision=c.revision THEN 'current' ELSE 'changed' END AS source_review_state";

    public static final String FROM = " FROM daily_events d LEFT JOIN captures c ON c.id=d.source_capture_id LEFT JOIN journals j ON j.id=d.source_journal_id";
}
