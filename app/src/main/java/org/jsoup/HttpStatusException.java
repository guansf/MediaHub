package org.jsoup;

import java.io.IOException;

public class HttpStatusException extends IOException {
    public final int statusCode;
    public final String url;

    public HttpStatusException(String message, int statusCode, String url) {
        super(message);
        this.statusCode = statusCode;
        this.url = url;
    }
}
