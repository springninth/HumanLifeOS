package cn.djlife.understanding;

import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class UnderstandingInboxTest {
    final ObjectMapper json=new ObjectMapper();
    @Test void onlyCurrentOccurredSuggestionsWithWorkToDoRaiseCentralAttention() throws Exception {
        JsonNode event=json.readTree("{\"event\":{\"event_date\":null},\"finance\":null,\"collection\":null}");
        assertTrue(UnderstandingInbox.actionable("pending","occurred",event,"succeeded",true,2,2),"unknown date remains actionable for human completion");
        JsonNode finance=json.readTree("{\"event\":null,\"finance\":{\"amount\":null},\"collection\":null}");
        assertTrue(UnderstandingInbox.actionable("pending","occurred",finance,"succeeded",true,2,2),"unknown amount remains actionable for human completion");
        for(String classification:new String[]{"planned","negated","uncertain"})assertFalse(UnderstandingInbox.actionable("pending",classification,event,"succeeded",true,2,2));
        assertFalse(UnderstandingInbox.actionable("pending","occurred",json.readTree("{\"event\":null,\"finance\":null,\"collection\":null}"),"succeeded",true,2,2),"existing facts only do not require a second confirmation");
        assertFalse(UnderstandingInbox.actionable("accepted","occurred",event,"succeeded",true,2,2));
        assertFalse(UnderstandingInbox.actionable("pending","occurred",event,"stale",true,2,2));
        assertFalse(UnderstandingInbox.actionable("pending","occurred",event,"succeeded",false,2,2));
        assertFalse(UnderstandingInbox.actionable("pending","occurred",event,"succeeded",true,3,2));
    }
}
