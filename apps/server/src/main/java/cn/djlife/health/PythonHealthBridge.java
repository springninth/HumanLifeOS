package cn.djlife.health;

import cn.djlife.platform.ApiException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Consumer;

@Component
public class PythonHealthBridge implements HealthBridge {
    private static final Logger log=LoggerFactory.getLogger(PythonHealthBridge.class);
    private final ObjectMapper json;
    private final String python;
    private final String pythonSource;
    private final Path script;

    public PythonHealthBridge(ObjectMapper json,
            @Value("${lifeos.health.python:python}") String python,
            @Value("${lifeos.project-root:.}") String projectRoot) {
        this.json=json;
        Path root=Path.of(projectRoot).toAbsolutePath().normalize();
        this.script=root.resolve("scripts/health_mi_bridge.py");
        Path windows=root.resolve(".runtime/health-venv/Scripts/python.exe");
        Path unix=root.resolve(".runtime/health-venv/bin/python");
        if(python!=null&&!python.isBlank()) {
            this.python=python;this.pythonSource="configured";
        } else if(Files.isRegularFile(windows)) {
            this.python=windows.toString();this.pythonSource="workspace_venv";
        } else if(Files.isRegularFile(unix)) {
            this.python=unix.toString();this.pythonSource="workspace_venv";
        } else {
            this.python="python";this.pythonSource="system_path";
        }
    }

    private ApiException unavailable(String phase,String rawCode) {
        String safeCode=rawCode!=null && rawCode.matches("[A-Za-z][A-Za-z0-9_]{0,79}")?rawCode:"BRIDGE_ERROR";
        boolean scriptPresent=Files.isRegularFile(script);
        log.warn("Health bridge unavailable: code={} phase={} python_source={} script_present={}",
            safeCode,phase,pythonSource,scriptPresent);
        return new ApiException(503,"HEALTH_BRIDGE_UNAVAILABLE","健康来源连接失败，请稍后重试。",
            Map.of("bridge_error_code",safeCode,"phase",phase,"python_source",pythonSource,
                "script_present",scriptPresent));
    }

    private void call(Map<String,Object> request, Consumer<Map<String,Object>> sink) {
        Process process=null;
        String phase="start";
        String fatalCode=null;
        try {
            process=new ProcessBuilder(python,script.toString())
                .directory(script.getParent().getParent().toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            phase="write";
            try (var input=process.getOutputStream()) {
                input.write((json.writeValueAsString(request)+"\n").getBytes(StandardCharsets.UTF_8));
            }
            phase="read";
            try (var reader=new BufferedReader(new InputStreamReader(process.getInputStream(),StandardCharsets.UTF_8))) {
                String line;
                while((line=reader.readLine())!=null) {
                    Map<String,Object> item=json.readValue(line,new TypeReference<>(){});
                    if("fatal".equals(item.get("kind")))fatalCode=Objects.toString(item.get("error_code"),"BRIDGE_FATAL");
                    sink.accept(item);
                }
            }
            phase="exit";
            if(process.waitFor()!=0) throw unavailable(phase,fatalCode==null?"PROCESS_EXIT_NONZERO":fatalCode);
        } catch (ApiException e) { throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable(phase,"InterruptedException");
        } catch (Exception e) {
            throw unavailable(phase,e.getClass().getSimpleName());
        } finally { if(process!=null && process.isAlive())process.destroyForcibly(); }
    }
    private Map<String,Object> one(Map<String,Object> request) {
        List<Map<String,Object>> responses=new ArrayList<>();
        call(request,responses::add);
        if(responses.size()!=1)throw unavailable("response","RESPONSE_COUNT_INVALID");
        if("fatal".equals(responses.get(0).get("kind")))
            throw unavailable("response",Objects.toString(responses.get(0).get("error_code"),"BRIDGE_FATAL"));
        return responses.get(0);
    }
    @Override public Map<String,Object> qrStart(UUID id,String region) {
        var result=one(Map.of("op","qr_start","connection_id",id.toString(),"region",region));
        if(!"waiting".equals(result.get("state")) || !(result.get("qr_image_data_url") instanceof String))
            throw unavailable("response","QR_RESPONSE_INVALID");
        return result;
    }
    @Override public Map<String,Object> qrPoll(UUID id,String region,String expected) {
        var request=new LinkedHashMap<String,Object>();
        request.put("op","qr_poll");request.put("connection_id",id.toString());request.put("region",region);
        request.put("expected_account_hash",expected);
        return one(request);
    }
    @Override public void sync(UUID id,String region,LocalDate start,LocalDate end,Consumer<Map<String,Object>> sink) {
        call(Map.of("op","sync","connection_id",id.toString(),"region",region,
                    "start_date",start.toString(),"end_date",end.toString(),
                    "metrics",List.of("daily_activity","sleep","heart_rate","spo2","stress","workouts")),sink);
    }
    @Override public void disconnect(UUID id) { one(Map.of("op","disconnect","connection_id",id.toString())); }
}
