package com.dot.videopocket;

import android.net.Uri;
import android.os.Handler;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebView;
import java.net.URI;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;

/** Asks the explicitly opted-in publisher in its own WebView session. Native code never reads cookies. */
final class OfflineAuthorization {
    private final Handler ui;
    private WebMessagePort port;
    private Runnable timeout;
    private long generation;

    OfflineAuthorization(Handler ui){this.ui=ui;}

    void cancel(){
        generation++;
        if(timeout!=null)ui.removeCallbacks(timeout);
        timeout=null;
        if(port!=null)try{port.close();}catch(RuntimeException ignored){}
        port=null;
    }

    void request(WebView web,String page,URI endpoint,Consumer<AuthorizedFile.Grant> ok,Consumer<String> failed){
        cancel();
        URI base=Policy.https(page);
        if(base==null||endpoint==null||AuthorizedFile.sameOrigin(page,endpoint.toString())==null||
            !Objects.equals(page,web.getUrl())){
            failed.accept("页面已变更或授权接口无效");return;
        }
        String origin="https://"+base.getHost().toLowerCase(Locale.ROOT);
        String ticket="videopocket-offline:"+UUID.randomUUID();
        long current=generation;
        WebMessagePort[] channel;
        try{channel=web.createWebMessageChannel();}
        catch(RuntimeException ex){failed.accept("当前浏览器无法请求离线授权");return;}
        port=channel[0];
        timeout=()->{
            if(current==generation){cancel();failed.accept("请求离线授权超时");}
        };
        ui.postDelayed(timeout,15000);
        try{
            port.setWebMessageCallback(new WebMessagePort.WebMessageCallback(){
                @Override public void onMessage(WebMessagePort sender,WebMessage message){
                    if(current!=generation)return;
                    cancel();
                    if(!Objects.equals(page,web.getUrl())){failed.accept("页面已变更");return;}
                    String data=message.getData();
                    if(data==null||data.length()>20000){failed.accept("网站返回的离线授权无效");return;}
                    try{
                        JSONObject response=new JSONObject(data);
                        int status=response.optInt("status",0);
                        if(status==401){failed.accept("请先在网站登录，再重新保存");return;}
                        if(status==403){failed.accept("网站未授权离线保存");return;}
                        JSONObject grant=response.optJSONObject("grant");
                        if(status!=200||grant==null){failed.accept("网站未返回可用的离线授权");return;}
                        Object bytes=grant.opt("bytes");
                        AuthorizedFile.Grant available=bytes instanceof Integer||bytes instanceof Long?
                            AuthorizedFile.grant(page,grant.optString("url",null),grant.optString("mime",null),
                                ((Number)bytes).longValue(),grant.optString("title",null)):null;
                        if(available==null){failed.accept("网站返回的离线文件无效");return;}
                        ok.accept(available);
                    }catch(JSONException ignored){failed.accept("网站返回的离线授权无效");}
                }
            },ui);
            web.evaluateJavascript(OfflinePageProtocol.script(origin,endpoint.toASCIIString(),ticket),result->{
                if(current!=generation||!Objects.equals(page,web.getUrl())||!"true".equals(result)){
                    try{channel[1].close();}catch(RuntimeException ignored){}
                    if(current==generation){cancel();failed.accept("当前页面无法请求离线授权");}
                    return;
                }
                try{web.postWebMessage(new WebMessage(ticket,new WebMessagePort[]{channel[1]}),Uri.parse(origin));}
                catch(RuntimeException ignored){
                    try{channel[1].close();}catch(RuntimeException dismissed){}
                    cancel();failed.accept("当前页面无法请求离线授权");
                }
            });
        }catch(RuntimeException ignored){
            try{channel[1].close();}catch(RuntimeException dismissed){}
            cancel();failed.accept("当前浏览器无法请求离线授权");
        }
    }
}

/** Pure script builder so the exact page-side handshake can be exercised without Android. */
final class OfflinePageProtocol {
    private OfflinePageProtocol(){}
    private static String quote(String value){
        return "\""+value.replace("\\","\\\\").replace("\"","\\\"")+"\"";
    }
    static String script(String origin,String endpoint,String ticket){
        return "(function(){'use strict';"
            +"const origin="+quote(origin)+",endpoint=new URL("+quote(endpoint)+"),ticket="+quote(ticket)+";"
            +"if(window.top!==window||location.origin!==origin||endpoint.origin!==origin)return false;"
            +"const timer=setTimeout(()=>window.removeEventListener('message',receive),13000);"
            +"function receive(event){if(event.data!==ticket||!event.ports||!event.ports[0])return;"
            +"window.removeEventListener('message',receive);clearTimeout(timer);"
            +"const port=event.ports[0],abort=new AbortController();"
            +"const deadline=setTimeout(()=>abort.abort(),12000);"
            +"async function request(){"
            +"try{const r=await fetch(endpoint.href,{method:'POST',credentials:'same-origin',"
            +"redirect:'error',cache:'no-store',headers:{Accept:'application/json'},signal:abort.signal});"
            +"if(r.status!==200)return {status:r.status};"
            +"if(!/^application\\/json(?:\\s*;|$)/i.test(r.headers.get('Content-Type')||'')||!r.body)return {status:0};"
            +"const reader=r.body.getReader(),decoder=new TextDecoder('utf-8',{fatal:true});let text='',size=0;"
            +"for(;;){const part=await reader.read();if(part.done)break;"
            +"size+=part.value.byteLength;if(size>12000){abort.abort();return {status:0};}"
            +"text+=decoder.decode(part.value,{stream:true});}"
            +"return {status:200,grant:JSON.parse(text+decoder.decode())};"
            +"}catch(ignored){return {status:0};}finally{clearTimeout(deadline);}}"
            +"request().then(result=>{port.postMessage(JSON.stringify(result));port.close();});}"
            +"window.addEventListener('message',receive);return true;})()";
    }
}
