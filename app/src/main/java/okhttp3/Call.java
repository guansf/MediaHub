package okhttp3;

import java.io.IOException;

public interface Call {
    Response execute() throws IOException;
    void enqueue(Callback callback);
    void cancel();
    boolean isExecuted();
    boolean isCanceled();
    Request request();
}
