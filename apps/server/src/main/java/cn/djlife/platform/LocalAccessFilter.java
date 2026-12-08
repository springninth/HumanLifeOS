package cn.djlife.platform;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.net.URI;
import java.util.Set;
import java.util.Arrays;
import java.util.stream.Collectors;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;

/** Host/Origin guard, not authentication. Cloud use requires loopback + authenticated tunnel. */
@Component
public class LocalAccessFilter extends OncePerRequestFilter {
    private static final Set<String> HOSTS=Set.of("127.0.0.1","localhost","[::1]");
    private final Set<String> trustedHosts;
    private final Set<String> trustedOrigins;
    public LocalAccessFilter(@Value("${lifeos.security.trusted-hosts:}") String hosts,
                             @Value("${lifeos.security.trusted-origins:}") String origins) {
        trustedHosts=parse(hosts); trustedOrigins=parse(origins);
        for(String origin:trustedOrigins) {
            URI uri=URI.create(origin);
            if(!"https".equals(uri.getScheme()) || uri.getHost()==null || uri.getRawUserInfo()!=null
                    || uri.getRawQuery()!=null || uri.getRawFragment()!=null
                    || !uri.getRawPath().isEmpty() || !trustedHosts.contains(uri.getHost()))
                throw new IllegalArgumentException("Trusted origins must be exact HTTPS origins with a trusted host");
        }
    }
    private static Set<String> parse(String value) {
        return Arrays.stream(value.split(",")).map(String::trim).filter(s->!s.isEmpty()).collect(Collectors.toUnmodifiableSet());
    }
    // Vite produces content-addressed /assets/name-HASH.js and .css files. Their URLs change on release.
    // All personal endpoints, documents and user-generated media remain uncached by shared intermediaries.
    private static final String PRIVATE_NO_STORE="private, no-store, max-age=0";
    private static final String REVALIDATE="private, no-cache, max-age=0, must-revalidate";
    private static final String IMMUTABLE="public, max-age=31536000, immutable";
    private static final Pattern VERSIONED_ASSET=Pattern.compile(
        "^/assets/(?:[A-Za-z0-9_./-]+/)?[A-Za-z0-9_.-]+[-.][A-Za-z0-9_-]{8,}\\.(?:js|mjs|css|woff2?|png|jpe?g|webp|avif|svg|ico|gif)$"
    );
    static String cacheControl(String method,String path) {
        if(!"GET".equals(method)&&!"HEAD".equals(method))return PRIVATE_NO_STORE;
        if(path==null||path.contains("..")||path.startsWith("/api/"))return PRIVATE_NO_STORE;
        if(VERSIONED_ASSET.matcher(path).matches())return IMMUTABLE;
        if("/".equals(path)||"/index.html".equals(path)||"/manifest.webmanifest".equals(path)
                ||"/favicon.svg".equals(path))return REVALIDATE;
        return PRIVATE_NO_STORE;
    }
    @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain) throws ServletException,IOException {
        res.setHeader("X-Content-Type-Options","nosniff");
        res.setHeader("Cache-Control",cacheControl(req.getMethod(),req.getRequestURI()));
        res.setHeader("Content-Security-Policy","default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; connect-src 'self'; frame-ancestors 'none'; base-uri 'self'; form-action 'self'");
        String origin=req.getHeader("Origin");
        boolean rejected=!HOSTS.contains(req.getServerName()) && !trustedHosts.contains(req.getServerName());
        if(origin!=null) {
            try {
                var uri=URI.create(origin);
                rejected|=!(trustedOrigins.contains(origin) || (HOSTS.contains(uri.getHost()) && ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))));
            } catch(Exception e) { rejected=true; }
        }
        boolean trustedLoginEntry=trustedHosts.contains(req.getServerName()) && origin==null
            && "GET".equals(req.getMethod()) && "/".equals(req.getRequestURI())
            && "document".equals(req.getHeader("Sec-Fetch-Dest"))
            && "navigate".equals(req.getHeader("Sec-Fetch-Mode"));
        if("cross-site".equals(req.getHeader("Sec-Fetch-Site")) && !trustedLoginEntry) rejected=true;
        if(rejected) {
            res.setHeader("Cache-Control",PRIVATE_NO_STORE);
            res.setStatus(403); res.setContentType("application/json;charset=UTF-8");
            res.getWriter().write("{\"code\":\"FORBIDDEN\",\"message\":\"请求来源不在允许范围内。\"}"); return;
        }
        try {
            chain.doFilter(req,res);
        } finally {
            // Missing/outdated asset URLs must never keep a cached error after a release.
            if(res.getStatus()>=400)res.setHeader("Cache-Control",PRIVATE_NO_STORE);
        }
    }
}
