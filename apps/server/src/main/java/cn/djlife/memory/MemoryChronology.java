package cn.djlife.memory;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

final class MemoryChronology {
    static final String TODAY = "(now() AT TIME ZONE 'Asia/Shanghai')::date";
    static final String DATE = "coalesce(m.observed_on, CASE WHEN s.revision=m.source_revision THEN s.source_date END)";
    static final String ORDER = " ORDER BY CASE WHEN "+DATE+">"+TODAY+" THEN 1 WHEN "+DATE+
        " IS NULL THEN 2 ELSE 0 END,"+DATE+" DESC NULLS LAST,m.created_at DESC,m.id DESC";
    private static final Pattern BOILERPLATE = Pattern.compile(
        "^(?:(?:在这次记录时|这次记录中|在这篇记录里)[，、：: ]*)?(?:本人|用户)(?:说(?:过)?|表示|提到|写道|称)[，：: ]*");

    static Map<String,Object> decorate(Map<String,Object> item) {
        String date = date(item);
        var chronology = new LinkedHashMap<String,Object>();
        chronology.put("date", date);
        chronology.put("group", date == null ? "undated" : date.compareTo(today().toString()) > 0 ? "future" : "past");
        item.put("chronology", chronology);
        item.put("reading_claim", readingClaim(item));
        return item;
    }

    static LocalDate today() {return LocalDate.now(ZoneId.of("Asia/Shanghai"));}

    static String date(Map<String,Object> item) {
        Object observed = item.get("observed_on");
        if (observed == null && Objects.equals(Objects.toString(item.get("source_revision"),""),
                Objects.toString(item.get("source_current_revision"),""))) observed = item.get("source_date");
        return Objects.toString(observed,null);
    }

    static String readingClaim(Map<String,Object> item) {
        String claim = item.get("claim").toString();
        if (!"automatic".equals(item.get("origin"))) return claim;
        String clean = BOILERPLATE.matcher(claim).replaceFirst("").strip();
        return clean.isEmpty() ? claim : clean;
    }
}
