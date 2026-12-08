package cn.djlife.understanding;

import com.fasterxml.jackson.databind.JsonNode;

/** Central attention includes useful current suggestions, not every interpretation. */
final class UnderstandingInbox {
    private UnderstandingInbox() {}
    static boolean actionable(String status,String classification,JsonNode proposal,String jobStatus,boolean sourceAvailable,long sourceRevision,long candidateRevision) {
        if(!"pending".equals(status) || !"succeeded".equals(jobStatus) || !sourceAvailable || sourceRevision!=candidateRevision || proposal==null || !proposal.isObject())return false;
        return "planned".equals(classification)||("occurred".equals(classification)&&(proposal.hasNonNull("event") || proposal.hasNonNull("finance") || proposal.hasNonNull("collection")));
    }
}
