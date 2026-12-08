package cn.djlife.understanding;

import cn.djlife.platform.ApiException;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.regex.Pattern;

/** Accept only a decimal or explicitly formatted RMB amount, never prose or currency conversion. */
final class UnderstandingMoney {
    private static final Pattern RMB=Pattern.compile("^(?:(?:人民币|CNY)\\s*)?(?:[¥￥]\\s*)?([0-9]{1,12}(?:\\.[0-9]{1,2})?)\\s*(?:元|块|人民币|CNY)?$",Pattern.CASE_INSENSITIVE);
    private UnderstandingMoney() {}
    static String normalize(JsonNode node) {
        if(node==null || node.isNull())return null;
        if(!node.isTextual() && !node.isNumber())throw invalid();
        var match=RMB.matcher(node.asText().strip());
        if(!match.matches())throw invalid();
        BigDecimal amount=new BigDecimal(match.group(1));
        if(amount.signum()<=0)throw invalid();
        return amount.setScale(2).toPlainString();
    }
    private static ApiException invalid() { return new ApiException(400,"INVALID_UNDERSTANDING_OUTPUT","模型金额应为明确的正数人民币金额；不能猜测文字、外币或模糊金额。"); }
}
