package com.dot.videopocket;

import java.io.*;
import java.net.*;
import java.nio.charset.CharacterCodingException;
import javax.net.ssl.SSLException;

/** Only predefined text is shown. Server messages can contain signed URLs. */
final class DownloadFailure extends IOException {
    DownloadFailure(String detail){super(detail);}

    static String http(int status){
        String hint;
        if(status==401)hint="需要身份验证，请在站点登录后重新申请保存";
        else if(status==403)hint="服务器拒绝访问，请确认下载权限或刷新页面";
        else if(status==404||status==410)hint="资源不存在或链接已失效，请刷新页面";
        else if(status==429)hint="请求过于频繁，请稍后重试或降低并发数";
        else if(status>=300&&status<400)hint="服务器要求重定向，当前下载方式不跟随跳转";
        else if(status>=500)hint="服务器暂时出错，请稍后重试";
        else hint="服务器未返回预期的完整文件";
        return "HTTP "+status+" · "+hint;
    }

    static String describe(Exception e){
        if(e instanceof DownloadFailure)return e.getMessage();
        if(e instanceof HlsCache.TooLarge)return "视频超过缓存上限，可在设置中调整缓存大小";
        if(e instanceof UnknownHostException)return "无法解析服务器域名，请检查网络或 DNS";
        if(e instanceof SSLException)return "HTTPS 安全连接失败，请检查网络和系统时间";
        if(e instanceof SocketTimeoutException||e instanceof InterruptedIOException)return "连接、读取或下载超时，请稍后重试";
        if(e instanceof SocketException)return "网络连接失败或已中断，请检查网络后重试";
        if(e instanceof EOFException)return "服务器返回的数据不完整，请重试";
        if(e instanceof CharacterCodingException)return "清单文本不是有效的 UTF-8 编码";
        if(e instanceof FileNotFoundException)return "无法打开本地文件，请检查存储空间";
        return "读取或校验失败，请检查网络、文件格式和可用空间";
    }

    static DownloadFailure playlist(String reason){
        switch(reason){
            case "Missing HLS header":return new DownloadFailure("响应缺少 #EXTM3U 清单头，可能返回了网页或错误页");
            case "Key tags are not supported":
            case "Protected variant":return new DownloadFailure("清单含密钥或保护标记，不支持离线缓存");
            case "Only VOD is supported":
            case "Expected a complete VOD playlist":return new DownloadFailure("未找到完整点播清单，暂不支持直播或未结束的播放列表");
            case "Playlist reference must be a public HTTPS URL":
            case "Invalid playlist reference":return new DownloadFailure("清单中的资源地址无效或不符合 HTTPS 要求");
            case "Repeated or excessive segment URIs":return new DownloadFailure("清单中有重复分段或分段数超限");
            case "Missing initialization map":return new DownloadFailure("分段缺少 fMP4 初始化信息，无法合并");
            case "Expected the fMP4 protocol level":return new DownloadFailure("HLS 协议版本与分段格式不匹配");
            case "Unsupported master playlist":
            case "Alternate or unknown rendition":return new DownloadFailure("主清单含不支持的音视频轨道或画质配置");
            default:return new DownloadFailure("清单格式不受支持或内容不完整（"+reason+"）");
        }
    }
}
