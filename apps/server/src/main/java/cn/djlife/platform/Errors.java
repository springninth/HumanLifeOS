package cn.djlife.platform;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.slf4j.LoggerFactory;
import java.util.*;

@RestControllerAdvice
public class Errors {
    private ResponseEntity<?> error(int status,String code,String message,Map<String,Object> details) {
        return ResponseEntity.status(status).body(Map.of("code",code,"message",message,"details",details,"request_id",UUID.randomUUID().toString()));
    }
    @ExceptionHandler(ApiException.class) ResponseEntity<?> api(ApiException e) { return error(e.status,e.code,e.getMessage(),e.details); }
    @ExceptionHandler({MethodArgumentNotValidException.class,HttpMessageNotReadableException.class,MethodArgumentTypeMismatchException.class,MissingServletRequestParameterException.class})
    ResponseEntity<?> invalid(Exception e) { return error(400,"INVALID_REQUEST","请检查输入内容、长度和日期格式。",Map.of()); }
    @ExceptionHandler(DataIntegrityViolationException.class) ResponseEntity<?> constraint(Exception e) { return error(409,"BUSINESS_CONFLICT","记录已存在或关联对象无效，请刷新后重试。",Map.of()); }
    @ExceptionHandler(MaxUploadSizeExceededException.class) ResponseEntity<?> uploadSize(Exception e) { return error(413,"BILL_TOO_LARGE","上传文件超过当前大小上限：单件 12 MB，本批 50 MB。",Map.of()); }
    @ExceptionHandler(Exception.class) ResponseEntity<?> unexpected(Exception e) {
        LoggerFactory.getLogger(Errors.class).error("Request failed",e);
        return error(500,"INTERNAL_ERROR","保存暂未完成，请保留内容后重试。",Map.of());
    }
}
