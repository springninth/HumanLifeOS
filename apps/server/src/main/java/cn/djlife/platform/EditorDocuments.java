package cn.djlife.platform;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

@Service
public class EditorDocuments {
    private final JdbcTemplate db;
    private final EditorReferences references;
    public EditorDocuments(JdbcTemplate db,EditorReferences references) { this.db=db;this.references=references; }
    public String validate(JsonNode doc) {
        if(doc==null || doc.isNull()) return null;
        if(doc.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>2000000 || !doc.path("type").asText().equals("doc")) throw invalid();
        walk(doc,0,new int[]{0},new HashSet<>());
        return doc.toString();
    }
    public void links(String type,UUID record,JsonNode doc) {
        Set<UUID> refs=new HashSet<>();
        if(doc!=null && !doc.isNull()) walk(doc,0,new int[]{0},refs);
        db.update("DELETE FROM editor_asset_links WHERE type=? AND record_id=?",type,record);
        for(UUID ref:refs) db.update("INSERT INTO editor_asset_links(type,record_id,asset_id) VALUES(?,?,?)",type,record,ref);
        references.index(type,record,doc);
    }
    private void walk(JsonNode n,int depth,int[] count,Set<UUID> refs) {
        if(depth>40 || ++count[0]>30000 || !n.isObject()) throw invalid();
        n.fieldNames().forEachRemaining(k->{if(!Set.of("type","attrs","content","text","marks").contains(k)) throw invalid();});
        String type=n.path("type").asText();
        if(!Set.of("doc","paragraph","heading","text","hardBreak","horizontalRule","blockquote","bulletList","orderedList","listItem","codeBlock","image","attachment","table","tableRow","tableCell","tableHeader","lifeReference").contains(type)) throw invalid();
        JsonNode attrs=n.get("attrs");
        if(attrs!=null) {
            if(!attrs.isObject()) throw invalid();
            Set<String> allowed=switch(type) {
                case "image" -> Set.of("assetId","src","alt","title","width","align");
                case "attachment" -> Set.of("assetId","name");
                case "lifeReference" -> Set.of("refId","label","targets");
                case "heading" -> Set.of("level"); case "orderedList" -> Set.of("start");
                case "codeBlock" -> Set.of("language");
                case "tableCell","tableHeader" -> Set.of("colspan","rowspan","colwidth"); default -> Set.of();
            };
            attrs.fieldNames().forEachRemaining(k->{if(!allowed.contains(k)) throw invalid();});
            if(type.equals("heading") && (!attrs.path("level").isInt() || attrs.path("level").asInt()<1 || attrs.path("level").asInt()>6)) throw invalid();
            if(type.equals("orderedList") && (!attrs.path("start").isInt() || attrs.path("start").asInt()<1)) throw invalid();
            if(type.equals("tableCell") || type.equals("tableHeader")) {
                for(String span:List.of("colspan","rowspan")) if(attrs.has(span) && (!attrs.get(span).isInt() || attrs.get(span).asInt()<1 || attrs.get(span).asInt()>100)) throw invalid();
                JsonNode widths=attrs.get("colwidth");
                if(widths!=null && !widths.isNull()) {
                    if(!widths.isArray() || widths.size()>100) throw invalid();
                    for(JsonNode width:widths) if(!width.isInt() || width.asInt()<1 || width.asInt()>10000) throw invalid();
                }
            }
            for(String name:List.of("alt","title","name","language")) if(attrs.has(name) && !attrs.get(name).isNull() && (!attrs.get(name).isTextual() || attrs.get(name).asText().length()>1000)) throw invalid();
        }
        if(type.equals("lifeReference")) {
            if(attrs==null || n.has("marks")) throw invalid();
            EditorReferences.uuid(attrs.path("refId"));EditorReferences.label(attrs);
            EditorReferences.targets(attrs.get("targets"),false);
        }
        if(type.equals("image") || type.equals("attachment")) {
            if(attrs==null || !attrs.path("assetId").isTextual()) throw invalid();
            UUID id; try { id=UUID.fromString(attrs.path("assetId").asText()); } catch(Exception e) { throw invalid(); }
            if(!id.toString().equalsIgnoreCase(attrs.path("assetId").asText())) throw invalid();
            var rows=db.queryForList("SELECT kind FROM editor_assets WHERE id=?",id);
            if(rows.isEmpty() || type.equals("image") && !rows.get(0).get("kind").equals("image")) throw invalid();
            if(type.equals("image") && (!attrs.path("src").asText().equals("/api/v1/editor-assets/"+id+"/content")
                || attrs.has("width") && (!attrs.get("width").isInt() || attrs.get("width").asInt()<10 || attrs.get("width").asInt()>100)
                || attrs.has("align") && (!attrs.get("align").isTextual() || !Set.of("left","center","right").contains(attrs.get("align").asText())))) throw invalid();
            refs.add(id);
        }
        if(n.has("text") && (!type.equals("text") || !n.get("text").isTextual())) throw invalid();
        if(type.equals("text") && !n.has("text")) throw invalid();
        if(n.has("marks")) {
            if(!n.get("marks").isArray()) throw invalid();
            for(JsonNode mark:n.get("marks")) {
                if(!mark.isObject() || !Set.of("bold","italic","strike","code","underline","link").contains(mark.path("type").asText())) throw invalid();
                mark.fieldNames().forEachRemaining(k->{if(!Set.of("type","attrs").contains(k)) throw invalid();});
                if(mark.has("attrs")) {
                    if(!mark.path("type").asText().equals("link") || !mark.get("attrs").isObject()) throw invalid();
                    mark.get("attrs").fieldNames().forEachRemaining(k->{if(!Set.of("href","target","rel","class").contains(k)) throw invalid();});
                    if(!mark.path("attrs").path("href").asText().matches("(?i)^(https?://|mailto:)[^\\s<>]{1,2000}$")) throw invalid();
                    for(String attr:List.of("target","rel","class")) if(mark.path("attrs").has(attr) && !mark.path("attrs").get(attr).isNull() && (!mark.path("attrs").get(attr).isTextual() || mark.path("attrs").get(attr).asText().length()>100)) throw invalid();
                } else if(mark.path("type").asText().equals("link")) throw invalid();
            }
        }
        if(n.has("content")) {
            if(!n.get("content").isArray() || Set.of("text","image","attachment","hardBreak","horizontalRule","lifeReference").contains(type)) throw invalid();
            for(JsonNode child:n.get("content")) {
                String childType=child.path("type").asText();
                Set<String> inline=Set.of("text","hardBreak","lifeReference"), blocks=Set.of("paragraph","heading","horizontalRule","blockquote","bulletList","orderedList","codeBlock","image","attachment","table");
                boolean allowed=switch(type) {
                    case "doc","blockquote","listItem","tableCell","tableHeader" -> blocks.contains(childType);
                    case "paragraph","heading" -> inline.contains(childType);
                    case "codeBlock" -> childType.equals("text");
                    case "bulletList","orderedList" -> childType.equals("listItem");
                    case "table" -> childType.equals("tableRow");
                    case "tableRow" -> Set.of("tableCell","tableHeader").contains(childType);
                    default -> false;
                };
                if(!allowed) throw invalid(); walk(child,depth+1,count,refs);
            }
        }
    }
    private static ApiException invalid() { return new ApiException(400,"INVALID_REQUEST","富文本格式或附件引用无效。"); }
}
