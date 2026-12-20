import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicBoolean;

public class DownloadManager {
    public enum Status { PENDING, RUNNING, DONE, CANCELLED, FAILED }

    private static final int MAX_RETRIES = 3;
    private static final int BUFFER = 64 * 1024;

    private final String url;
    private final Path outDir;
    private final HttpClient client;

    private final AtomicBoolean cancelled = new AtomicBoolean(false);

    private volatile Status status = Status.PENDING;
    private volatile long total = -1;       // -1 = неизвестно
    private volatile long downloaded = 0;
    private volatile String error = null;

    public DownloadManager(String url, Path outDir, HttpClient client) {
        this.url = url;
        this.outDir = outDir;
        this.client = client;
    }

    public String getUrl()       { return url; }
    public Status getStatus()    { return status; }
    public long   getTotal()     { return total; }
    public long   getDownloaded(){ return downloaded; }
    public String getError()     { return error; }

    public void cancel() {
        cancelled.set(true);
    }

    public boolean isCancelled() { return cancelled.get(); }

    public String getFileName() {
        String path = URI.create(url).getPath();
        String name = path.substring(path.lastIndexOf('/') + 1);
        return name.isEmpty() ? "index.html" : name;
    }

    public void run() {
        if (cancelled.get()) { status = Status.CANCELLED; return; }
        status = Status.RUNNING;

        int attempt = 0;
        while (attempt <= MAX_RETRIES) {
            attempt++;
            try {
                downloadOnce();
                if (cancelled.get()) {
                    status = Status.CANCELLED;
                } else {
                    status = Status.DONE;
                }
                return;
            } catch (Exception e) {
                if (cancelled.get()) {
                    status = Status.CANCELLED;
                    return;
                }
                error = e.getMessage();
                if (attempt > MAX_RETRIES) {
                    status = Status.FAILED;
                    return;
                }
                try {
                    Thread.sleep(1000L * attempt); // простая задержка
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    status = Status.CANCELLED;
                    return;
                }
            }
        }
    }

    private void downloadOnce() throws Exception {
        Files.createDirectories(outDir);

        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).GET().build();
        HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());

        if (resp.statusCode() >= 400) {
            throw new RuntimeException("HTTP " + resp.statusCode());
        }

        long contentLength = resp.headers()
                .firstValueAsLong("Content-Length")
                .orElse(-1);
        total = contentLength;
        downloaded = 0;

        Path target = outDir.resolve(getFileName());
        Path tmp = outDir.resolve(getFileName() + ".part");

        try (InputStream in = resp.body();
             OutputStream out = Files.newOutputStream(tmp)) {

            byte[] buf = new byte[BUFFER];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (cancelled.get()) {
                    throw new RuntimeException("cancelled");
                }
                out.write(buf, 0, n);
                downloaded += n;
            }
        }

        Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
}