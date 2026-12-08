package cn.djlife.analysis;

import cn.djlife.platform.ApiException;
import java.io.IOException;
import java.util.*;

/** Shared safe failure vocabulary. It describes recovery, never token usage or automatic retries. */
public final class AiFailure {
    private AiFailure() {}
    public static String diagnostic(String input){
        String text=Objects.toString(input,"").toLowerCase(Locale.ROOT);
        if(text.contains("schema")&&(text.contains("not valid json")||text.contains("invalid schema")||text.contains("failed to read")))return "CODEX_SCHEMA_INVALID";
        if(text.contains("unknown feature")||text.contains("unrecognized feature")||text.contains("unexpected argument")||text.contains("unrecognized argument")||text.contains("invalid config"))return "CODEX_CONFIGURATION_UNSUPPORTED";
        if(text.contains("not supported")&&text.contains("model")||text.contains("model_not_found"))return "CODEX_MODEL_UNSUPPORTED";
        if(text.contains("not logged in")||text.contains("unauthorized")||text.contains("authentication")||text.contains("access token could not be refreshed")||text.contains("refresh_token_reused"))return "CODEX_NOT_CONNECTED";
        if(text.contains("rate limit")||text.contains("usage limit")||text.contains("quota")||text.contains("resource_exhausted"))return "CODEX_RATE_LIMITED";
        if(text.contains("access is denied")||text.contains("permission denied"))return "CODEX_RUNTIME_PERMISSION";
        if(text.contains("error sending request")||text.contains("failed to send request")||text.contains("failed to connect")||text.contains("connection reset")||text.contains("connection refused")||text.contains("network is unreachable")||text.contains("network unreachable")||text.contains("could not resolve")||text.contains("dns error")||text.contains("tls handshake")||text.contains("proxy connect"))return "CODEX_NETWORK_UNAVAILABLE";
        if(text.contains("request timed out")||text.contains("operation timed out"))return "CODEX_TIMEOUT";
        return "";
    }
    public static String code(Throwable failure){
        if(failure instanceof ApiException api)return api.code;
        if(failure instanceof InterruptedException)return "CODEX_INTERRUPTED";
        String known=diagnostic(failure.getMessage());if(!known.isEmpty())return known;
        if(failure instanceof com.fasterxml.jackson.core.JsonProcessingException)return "CODEX_INVALID_OUTPUT";
        if(failure instanceof IOException){String message=Objects.toString(failure.getMessage(),"").toLowerCase(Locale.ROOT);if(message.contains("cannot run program")||message.contains("createprocess error=2"))return "CODEX_UNAVAILABLE";return "CODEX_IO_FAILED";}
        return "UNDERSTANDING_PROVIDER_FAILED";
    }
    public static String category(String code){
        if(code==null)return "unknown";
        return switch(code){
            case "CODEX_RATE_LIMITED","AI_API_RATE_LIMITED"->"rate_limit";
            case "CODEX_NOT_CONNECTED","AI_API_AUTH_FAILED"->"authentication";
            case "CODEX_NETWORK_UNAVAILABLE"->"network";
            case "CODEX_TIMEOUT","CODEX_INTERRUPTED","WORKER_LEASE_EXPIRED"->"timeout";
            case "CODEX_SCHEMA_INVALID","CODEX_CONFIGURATION_UNSUPPORTED","CODEX_MODEL_UNSUPPORTED","CODEX_RUNTIME_PERMISSION","CODEX_UNAVAILABLE","CODEX_EVENT_FORMAT_UNSUPPORTED"->"configuration";
            case "CODEX_INVALID_OUTPUT","CODEX_OUTPUT_TOO_LARGE","CODEX_TOOL_OUTPUT_REJECTED","CODEX_EVENT_ERROR","INVALID_UNDERSTANDING_OUTPUT"->"invalid_output";
            case "SOURCE_CHANGED","SOURCE_REVISION_MISMATCH","SOURCE_IN_TRASH","REVISION_MISMATCH","UNDERSTANDING_INPUT_LIMIT","UNDERSTANDING_EMPTY_SOURCE"->"source_changed";
            default->"unknown";
        };
    }
    public static boolean blocked(String code){return Set.of("rate_limit","authentication","configuration").contains(category(code));}
    public static Map<String,Object> recovery(String code){String category=category(code);boolean retryable=!category.equals("source_changed");String action=switch(category){case "rate_limit"->"retry_after_limit_reset";case "authentication"->"sign_in_again";case "network"->"check_network_then_retry";case "timeout"->"retry_manually";case "configuration"->"fix_configuration_then_retry";case "invalid_output"->"review_output_then_retry";case "source_changed"->"save_current_source";default->"check_runtime_then_retry";};return Map.of("category",category,"retryable",retryable,"next_action",action,"requires_new_grant",retryable,"same_source_revision_allowed",retryable);}
    public static String message(String code){if("AI_API_AUTH_FAILED".equals(code))return "API 认证或访问权限失败；检查密钥和服务权限后主动重试。";return switch(category(code)){case "rate_limit"->"当前模型额度或请求频率受限；恢复后请主动重试，无需修改原文。";case "authentication"->"Codex账户连接失效；重新登录后请主动重试，无需修改原文。";case "network"->"模型连接暂时失败；检查网络后请主动重试，已有内容已保留。";case "timeout"->"本次模型执行超时或中断，已停止；可主动重新授权一次。";case "configuration"->"当前CLI、模型或运行配置不可用；修复配置后可主动重试。";case "invalid_output"->"模型输出未通过核验，未据此写入事实；可检查输出后主动重试。";case "source_changed"->"来源已变化或不可用，请保存并处理当前版本。";default->"本次模型操作失败，已停止；已有内容保留，请检查通道后主动重试。";};}
    public static ApiException exception(String code){int status=switch(category(code)){case "rate_limit"->429;case "timeout"->504;case "invalid_output"->502;case "source_changed"->412;default->503;};return new ApiException(status,code,message(code),Map.of("recovery",recovery(code)));}
    public static ApiException result(CodexDayAnalysisService.Result result){String code=result.timedOut()?"CODEX_TIMEOUT":result.oversized()?"CODEX_OUTPUT_TOO_LARGE":result.diagnosticCode();if(code==null||code.isBlank())code=diagnostic(result.output());if(code.isBlank())code="CODEX_FAILED";return exception(code);}
    public static Map<String,Object> forState(String status,String code){if(Set.of("LONG_RECORD_AUTH_REQUIRED","AUTO_DISABLED").contains(Objects.toString(code,"")))return null;if(Set.of("stale","cancelled").contains(Objects.toString(status,""))&&Set.of("SOURCE_CHANGED","SOURCE_IN_TRASH").contains(Objects.toString(code,"")))return recovery(code);if(!Set.of("failed","blocked","paused").contains(Objects.toString(status,""))||code==null||code.isBlank())return null;return recovery(code);}
}
