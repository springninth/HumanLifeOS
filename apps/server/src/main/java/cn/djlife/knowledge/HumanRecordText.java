package cn.djlife.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.regex.Pattern;

/** Human display projection only: original stored text and richdoc are never modified. */
public final class HumanRecordText {
    public record Display(String title,String body) {}
    private HumanRecordText() {}
    public static Display display(String raw,JsonNode doc,String fallback) {
        String title=null,body=raw==null?"":raw;
        if(doc!=null && doc.path("content").isArray())for(JsonNode node:doc.get("content"))if(node.path("type").asText().equals("heading") && node.path("attrs").path("level").asInt()==1) { title=plainNode(node);break; }
        var heading=Pattern.compile("(?m)^#\\s+(.+?)\\s*$").matcher(body);
        if(heading.find()) { if(title==null)title=plain(heading.group(1));body=body.substring(0,heading.start())+body.substring(heading.end()); }
        if(title==null || title.isBlank()) {
            if(fallback==null || fallback.isBlank()) {
                String projected=plain(body).strip();var sentence=Pattern.compile("^(.{1,120}?)(?:[。！？!?](?:\\s|$)|\\r?\\n|$)").matcher(projected);
                title=sentence.find()?sentence.group(1):UnicodeSlices.prefix(projected,120);
                body=projected.substring(Math.min(title.length(),projected.length())).replaceFirst("^[。！？!?]","").strip();
                if(title.isBlank())title="无标题记录";
            } else title=plain(fallback);
        }
        return new Display(UnicodeSlices.prefix(title,120),plain(body).strip());
    }
    static String plain(String value) {
        return value.replaceAll("!\\[([^]]*)]\\([^)]*\\)","$1").replaceAll("\\[([^]]+)]\\([^)]*\\)","$1")
            .replaceAll("(?m)^#{1,6}\\s+","").replaceAll("(?m)^[-+*]\\s+","").replaceAll("(?m)^>\\s?","").replaceAll("\\*\\*([^*]+)\\*\\*","$1")
            .replaceAll("__([^_]+)__","$1").replaceAll("~~([^~]+)~~","$1").replaceAll("`([^`]+)`","$1")
            .replaceAll("\\\\([\\\\`*_{}\\[\\]()#+.!>~|\\-])","$1");
    }
    private static String plainNode(JsonNode node) { if(node.has("text"))return node.get("text").asText();StringBuilder text=new StringBuilder();if(node.path("content").isArray())for(JsonNode child:node.get("content"))text.append(plainNode(child));return text.toString(); }
}
