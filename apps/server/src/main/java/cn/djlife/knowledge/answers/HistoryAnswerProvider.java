package cn.djlife.knowledge.answers;
import com.fasterxml.jackson.databind.JsonNode;
public interface HistoryAnswerProvider {
 String model();
 JsonNode invoke(String stage,String input)throws Exception;
 default boolean supportsAgent(){return false;}
}
