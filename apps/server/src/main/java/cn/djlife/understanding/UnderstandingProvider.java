package cn.djlife.understanding;

import com.fasterxml.jackson.databind.JsonNode;

/** Replaceable model transport. It returns proposals, never writes domain facts. */
public interface UnderstandingProvider {
    String model();
    JsonNode understand(String text,String context) throws Exception;
    default JsonNode understand(String text,String context,int schemaVersion) throws Exception { return understand(text,context); }
}
