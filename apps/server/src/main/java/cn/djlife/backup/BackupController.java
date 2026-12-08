package cn.djlife.backup;

import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import org.springframework.core.io.FileSystemResource;
import java.util.*;

@RestController @RequestMapping("/api/v1/backups")
public class BackupController {
    private final DatabaseBackups backups;
    public BackupController(DatabaseBackups backups){this.backups=backups;}
    @GetMapping Map<String,Object> list(){return Map.of("items",backups.list(),"scope",DatabaseBackups.scope());}
    @PostMapping @ResponseStatus(HttpStatus.ACCEPTED) Map<String,Object> create(@RequestHeader("Idempotency-Key") UUID id){return backups.start(id);}
    @PostMapping("/{id}/verify") @ResponseStatus(HttpStatus.ACCEPTED) Map<String,Object> verify(@PathVariable UUID id){return backups.verify(id);}
    @GetMapping("/{id}/download") ResponseEntity<FileSystemResource> download(@PathVariable UUID id){
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\"DJlife-backup-"+id+".zip\"")
            .contentType(MediaType.APPLICATION_OCTET_STREAM).body(new FileSystemResource(backups.download(id)));
    }
}
