package cn.djlife.health;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/** Boundary for the pinned local Python transport; fake implementations exercise ingestion without an account. */
public interface HealthBridge {
    Map<String,Object> qrStart(UUID connectionId, String region);
    Map<String,Object> qrPoll(UUID connectionId, String region, String expectedAccountHash);
    void sync(UUID connectionId, String region, LocalDate start, LocalDate end, Consumer<Map<String,Object>> sink);
    void disconnect(UUID connectionId);
}
