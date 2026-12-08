package cn.djlife.platform;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import static org.junit.jupiter.api.Assertions.*;

class LocalAccessFilterTest {
    @Test void accessLoginAllowsOnlyTrustedRootNavigation() throws Exception {
        var filter=new LocalAccessFilter("example.com","https://example.com");
        var request=new MockHttpServletRequest("GET","/");request.setServerName("example.com");
        request.addHeader("Sec-Fetch-Site","cross-site");request.addHeader("Sec-Fetch-Dest","document");request.addHeader("Sec-Fetch-Mode","navigate");
        var response=new MockHttpServletResponse();filter.doFilter(request,response,(req,res)->((jakarta.servlet.http.HttpServletResponse)res).setStatus(204));assertEquals(204,response.getStatus());
        request.setRequestURI("/api/v1/state");response=new MockHttpServletResponse();filter.doFilter(request,response,(req,res)->{});assertEquals(403,response.getStatus());
        request.setRequestURI("/");request.setMethod("POST");response=new MockHttpServletResponse();filter.doFilter(request,response,(req,res)->{});assertEquals(403,response.getStatus());
        request.setMethod("GET");request.addHeader("Origin","https://foreign.test");response=new MockHttpServletResponse();filter.doFilter(request,response,(req,res)->{});assertEquals(403,response.getStatus());
        request.removeHeader("Origin");request.setServerName("localhost");response=new MockHttpServletResponse();filter.doFilter(request,response,(req,res)->{});assertEquals(403,response.getStatus());
    }
    private int status(LocalAccessFilter filter,String host,String origin) throws Exception {
        var request=new MockHttpServletRequest(); request.setServerName(host);
        if(origin!=null)request.addHeader("Origin",origin);
        var response=new MockHttpServletResponse();
        filter.doFilter(request,response,(req,res)->response.setStatus(204));
        return response.getStatus();
    }
    @Test void localhostDefaultsRemainLocal() throws Exception {
        var filter=new LocalAccessFilter("","");
        assertEquals(204,status(filter,"localhost","http://localhost:5173"));
        assertEquals(403,status(filter,"example.com","https://example.com"));
    }
    @Test void cloudOriginsMatchExactly() throws Exception {
        var filter=new LocalAccessFilter("example.com","https://example.com");
        assertEquals(204,status(filter,"example.com","https://example.com"));
        assertEquals(204,status(filter,"localhost",null));
        for(String origin:new String[]{"http://example.com","https://example.com.evil.test","https://example.com:444","https://foreign.test","null"})
            assertEquals(403,status(filter,"example.com",origin),origin);
        assertEquals(403,status(filter,"foreign.test","https://example.com"));
    }
    @Test void unsafeConfigurationFailsClosed() {
        assertThrows(IllegalArgumentException.class,()->new LocalAccessFilter("example.com","http://example.com"));
    }
    private String headersFor(String method,String path,boolean reject) throws Exception {
        var filter=new LocalAccessFilter("life.example.com","https://life.example.com");
        var request=new MockHttpServletRequest(method,path);
        request.setServerName(reject?"outside.example":"life.example.com");
        if(reject)request.addHeader("Origin","https://outside.example");
        var response=new MockHttpServletResponse();
        filter.doFilter(request,response,(req,res)->((jakarta.servlet.http.HttpServletResponse)res).setStatus(200));
        if(reject)assertEquals(403,response.getStatus());else assertEquals(200,response.getStatus());
        return response.getHeader("Cache-Control");
    }
    @Test void productionHashedAssetsAreImmutableButUnversionedAssetsAreNot() throws Exception {
        var immutable="public, max-age=31536000, immutable";
        for(String path:new String[]{
            "/assets/index-BUiEl0gS.js",
            "/assets/index-Df2G1oP1.css",
            "/assets/chunks/workspace-B8n4Tx79.js",
            "/assets/logo.a12Bc34d.svg",
            "/assets/font-h9R2Xt48.woff2"
        }) {
            assertEquals(immutable,headersFor("GET",path,false),path);
            assertEquals(immutable,headersFor("HEAD",path,false),path);
        }
        for(String path:new String[]{
            "/assets/index.js",
            "/assets/index.css",
            "/assets/secret-123.js",
            "/assets/../api/v1/state",
            "/media/personal-photo-abcdefgh.png",
            "/api/v1/state",
            "/api/v1/context/range",
            "/api/v1/export"
        })assertEquals("private, no-store, max-age=0",headersFor("GET",path,false),path);
    }
    @Test void htmlManifestAndIconRevalidateButPrivateApiAndRejectedRequestsNeverCache() throws Exception {
        for(String path:new String[]{"/","/index.html","/manifest.webmanifest","/favicon.svg"})
            assertEquals("private, no-cache, max-age=0, must-revalidate",headersFor("GET",path,false));
        assertEquals("private, no-store, max-age=0",headersFor("POST","/assets/index-BUiEl0gS.js",false));
        assertEquals("private, no-store, max-age=0",headersFor("GET","/assets/index-BUiEl0gS.js",true));
        assertEquals("private, no-store, max-age=0",headersFor("GET","/api/v1/state",false));
    }

    @Test void missingHashedAssetAndServerErrorAreNotNegativelyCached() throws Exception {
        var filter=new LocalAccessFilter("","");
        for(int errorStatus:new int[]{404,500}) {
            var request=new MockHttpServletRequest("GET","/assets/index-BUiEl0gS.js");
            request.setServerName("localhost");
            var response=new MockHttpServletResponse();
            filter.doFilter(request,response,(req,res)->((jakarta.servlet.http.HttpServletResponse)res).setStatus(errorStatus));
            assertEquals(errorStatus,response.getStatus());
            assertEquals("private, no-store, max-age=0",response.getHeader("Cache-Control"));
        }
    }

}

