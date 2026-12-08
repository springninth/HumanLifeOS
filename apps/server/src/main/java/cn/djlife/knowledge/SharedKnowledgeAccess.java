package cn.djlife.knowledge;

import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;
import cn.djlife.platform.ApiException;
import java.util.*;

/** The same authority is consumed by HTTP, local tools and internal Java readers. */
@Service @Primary
public class SharedKnowledgeAccess implements KnowledgeAccess {
    private final KnowledgeQueryService canonical;private final KnowledgeSemanticSearch semantic;private final KnowledgeSemanticIndex index;
    public SharedKnowledgeAccess(KnowledgeQueryService canonical,KnowledgeSemanticSearch semantic,KnowledgeSemanticIndex index){this.canonical=canonical;this.semantic=semantic;this.index=index;}
    public Map<String,Object> capabilities(){var result=new LinkedHashMap<>(canonical.capabilities());result.put("supported_matches",List.of("literal","semantic","hybrid"));result.put("semantic",index.status());return result;}
    public Map<String,Object> query(Query input){if(input==null)throw new ApiException(400,"KNOWLEDGE_INVALID_INPUT","缺少查询。");String mode=input.match()==null?"literal":input.match();if(!Set.of("literal","semantic","hybrid").contains(mode))throw new ApiException(400,"KNOWLEDGE_MATCH_UNSUPPORTED","不支持的检索方式。");return mode.equals("literal")?canonical.query(input):semantic.query(input);}
    public Map<String,Object> versions(Reference reference){return canonical.versions(reference);}
    public Map<String,Object> relations(Relations input){return canonical.relations(input);}
    public Map<String,Object> read(Read input){return canonical.read(input);}public Map<String,Object> context(Context input){return canonical.context(input);}public Map<String,Object> relatedWork(String text){return canonical.relatedWork(text);}
}
