package cn.djlife.finance;

import cn.djlife.platform.CommandBus;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

final class FinanceSourceKey {
    private FinanceSourceKey() {}

    static String of(CommandBus commands, String platform, String file, String sheet) {
        try {
            byte[] value=commands.encode(List.of(platform,file,sheet)).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
