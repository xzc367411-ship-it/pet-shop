package com.petshop.log.aspect;

import com.petshop.log.annotation.LogOperation;
import com.petshop.log.entity.SysLog;
import com.petshop.log.service.SysLogService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.petshop.security.JwtUtil;
import io.jsonwebtoken.Claims;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import javax.servlet.http.HttpServletRequest;
import java.lang.reflect.Method;
import java.util.Date;

@Aspect
@Component
public class LogAspect {

    @Autowired
    private SysLogService sysLogService;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtUtil jwtUtil;

    private static final String KEY_USERNAME = "username";

    @Pointcut("@annotation(com.petshop.log.annotation.LogOperation)")
    public void logPointCut() {
    }

    @Around("logPointCut()")
    public Object around(ProceedingJoinPoint point) throws Throwable {
        long beginTime = System.currentTimeMillis();
        Object result = point.proceed();
        long time = System.currentTimeMillis() - beginTime;
        saveLog(point, time);
        return result;
    }

    private void saveLog(ProceedingJoinPoint joinPoint, long time) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();

        SysLog sysLog = new SysLog();

        // 设置操作描述和方法名
        LogOperation logOperation = method.getAnnotation(LogOperation.class);
        if (logOperation != null) {
            sysLog.setOperation(logOperation.value());
        }
        sysLog.setMethod(joinPoint.getTarget().getClass().getName() + "." + signature.getName() + "()");

        // 提取请求参数
        setLogParams(sysLog, joinPoint.getArgs());

        // 设置 IP 和用户信息
        HttpServletRequest request = ((ServletRequestAttributes) RequestContextHolder.getRequestAttributes()).getRequest();
        sysLog.setIp(request.getRemoteAddr());
        extractUserFromToken(sysLog, request.getHeader("Authorization"));

        // 兜底：Token 中拿不到用户名时，从请求参数 JSON 中提取
        fillUsernameFromParams(sysLog);

        sysLog.setTime(time);
        sysLog.setCreateTime(new Date());
        sysLogService.save(sysLog);
    }

    /** 序列化请求参数并截断至 2000 字符 */
    private void setLogParams(SysLog sysLog, Object[] args) {
        try {
            if (args != null && args.length > 0 && !(args[0] instanceof HttpServletRequest)) {
                String params = objectMapper.writeValueAsString(args[0]);
                sysLog.setParams(params.length() > 2000 ? params.substring(0, 2000) : params);
            }
        } catch (Exception e) {
            sysLog.setParams("无法序列化参数");
        }
    }

    /** 从 JWT Token 中提取 userId 和 username */
    private void extractUserFromToken(SysLog sysLog, String token) {
        if (token == null || !token.startsWith("Bearer ")) {
            return;
        }
        try {
            Claims claims = jwtUtil.parseToken(token.substring(7));
            sysLog.setUserId(claims.get("userId", Long.class));
            sysLog.setUsername(claims.get(KEY_USERNAME, String.class));
        } catch (Exception e) {
            sysLog.setUsername("未知用户");
        }
    }

    /** 从请求参数 JSON 中提取 username/phone 作为备选用户名 */
    private void fillUsernameFromParams(SysLog sysLog) {
        if (sysLog.getUsername() != null || sysLog.getParams() == null) {
            if (sysLog.getUsername() == null) {
                sysLog.setUsername("未知用户");
            }
            return;
        }
        try {
            JsonNode jsonNode = objectMapper.readTree(sysLog.getParams());
            if (jsonNode != null && jsonNode.has(KEY_USERNAME)) {
                sysLog.setUsername(jsonNode.get(KEY_USERNAME).asText());
            } else if (jsonNode != null && jsonNode.has("phone")) {
                sysLog.setUsername(jsonNode.get("phone").asText());
            } else {
                sysLog.setUsername("未登录用户");
            }
        } catch (Exception e) {
            sysLog.setUsername("未登录用户");
        }
    }
}
