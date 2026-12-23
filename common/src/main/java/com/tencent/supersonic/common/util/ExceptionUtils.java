package com.tencent.supersonic.common.util;

import org.apache.commons.lang3.StringUtils;

import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/**
 * 异常原因展示工具（issue #53）：解析失败要把"真实原因"带给用户，而大模型超时在异常链上往往不是根因帧 （如 okhttp 的 InterruptedIOException:
 * timeout 下面还挂着 SocketException: Socket closed）， 只取根因会把"超时"显示成"连接被关闭"。
 */
public class ExceptionUtils {

    /** 与超时相关的异常消息片段（okhttp call timeout / JDK HttpClient / 各类客户端的措辞） */
    private static final Pattern TIMEOUT_MESSAGE = Pattern.compile("(?i)time.?out|timed out");

    private ExceptionUtils() {}

    /** 异常链上是否出现超时类异常或超时措辞 */
    public static boolean isTimeout(Throwable e) {
        Throwable t = e;
        while (t != null) {
            if (t instanceof InterruptedIOException || t instanceof SocketTimeoutException
                    || t instanceof HttpTimeoutException || t instanceof TimeoutException) {
                return true;
            }
            if (StringUtils.isNotBlank(t.getMessage())
                    && TIMEOUT_MESSAGE.matcher(t.getMessage()).find()) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    /** 挑选异常链上最适合向用户展示的一帧：优先超时类异常，否则取根因 */
    public static Throwable mostRelevantCause(Throwable e) {
        if (e == null) {
            return null;
        }
        Throwable root = e;
        Throwable t = e;
        while (t != null) {
            if (isTimeoutFrame(t)) {
                return t;
            }
            if (t.getCause() == null || t.getCause() == t) {
                root = t;
            }
            t = t.getCause();
        }
        return root;
    }

    /** 一帧异常的简述：SimpleClassName(: message)? */
    public static String describeFrame(Throwable t) {
        if (t == null) {
            return "unknown";
        }
        return t.getClass().getSimpleName()
                + (StringUtils.isBlank(t.getMessage()) ? "" : ": " + t.getMessage());
    }

    private static boolean isTimeoutFrame(Throwable t) {
        return t instanceof InterruptedIOException || t instanceof SocketTimeoutException
                || t instanceof HttpTimeoutException || t instanceof TimeoutException
                || (StringUtils.isNotBlank(t.getMessage())
                        && TIMEOUT_MESSAGE.matcher(t.getMessage()).find());
    }
}
