package com.dot.videopocket;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import javax.net.ssl.SSLException;

/** Only display fixed messages. Redirect URLs may contain temporary credentials. */
final class UpdateFailure extends IOException {
    UpdateFailure(String detail) { super(detail); }

    static UpdateFailure http(int status, String remaining, String retryAfter) {
        String prefix = "HTTP " + status + " · ";
        if (status == 429 || (status == 403 && ("0".equals(remaining) || retryAfter != null)))
            return new UpdateFailure(prefix + "GitHub 请求过于频繁，请稍后重试。");
        if (status == 403) return new UpdateFailure(prefix + "访问被拒绝，请切换网络后重试。");
        if (status == 404) return new UpdateFailure(prefix + "未找到发布文件或版本，请稍后重试。");
        return new UpdateFailure(prefix + "更新服务请求失败，请稍后重试。");
    }

    static String describe(Exception error, String fallback) {
        if (error instanceof UpdateFailure) return error.getMessage();
        if (error instanceof SocketTimeoutException) return "连接或读取超时，请切换网络后重试。";
        if (error instanceof UnknownHostException) return "无法解析服务器域名，请检查网络和 DNS 设置。";
        if (error instanceof SSLException) return "安全连接失败，请检查系统时间和网络环境。";
        return fallback;
    }
}
