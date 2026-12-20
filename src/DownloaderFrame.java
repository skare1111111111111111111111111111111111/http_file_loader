import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class DownloaderFrame extends JFrame {

    private final DefaultTableModel model;
    private final JTable table;
    private final JTextField dirField = new JTextField(System.getProperty("user.dir"), 30);
    private final JSpinner threadsSpinner = new JSpinner(new SpinnerNumberModel(3, 1, 10, 1));
    private final JTextField urlField = new JTextField(35);   // <-- поле для вставки URL

    private final List<DownloadManager> tasks = new ArrayList<>();
    private final List<Integer> taskRows = new ArrayList<>();
    private final AtomicInteger doneCount = new AtomicInteger();
    private ExecutorService executor;

    private final javax.swing.Timer timer;

    public DownloaderFrame() {
        setTitle("Многопоточный загрузчик файлов");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setSize(950, 560);
        setLocationRelativeTo(null);

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        JButton loadBtn = new JButton("Загрузить список URL");
        JButton chooseDir = new JButton("...");
        JButton startBtn = new JButton("Старт");
        JButton cancelBtn = new JButton("Отменить выбранную");
        JButton removeBtn = new JButton("Удалить выбранную");

        top.add(loadBtn);
        top.add(new JLabel("OutputPath:"));
        top.add(dirField);
        top.add(chooseDir);
        top.add(new JLabel("Потоков:"));
        top.add(threadsSpinner);
        top.add(startBtn);
        top.add(cancelBtn);
        top.add(removeBtn);
        add(top, BorderLayout.NORTH);

        JPanel urlPanel = new JPanel(new FlowLayout(FlowLayout.LEFT));
        urlPanel.add(new JLabel("URL:"));
        urlPanel.add(urlField);
        JButton addUrlBtn = new JButton("Добавить URL");
        urlPanel.add(addUrlBtn);
        JLabel hint = new JLabel("(можно несколько через пробел или ;)");
        hint.setForeground(Color.GRAY);
        urlPanel.add(hint);

        model = new DefaultTableModel(new Object[]{"URL", "Статус", "Прогресс", "Размер"}, 0) {
            @Override public boolean isCellEditable(int r, int c) { return false; }
        };
        table = new JTable(model);
        table.setRowHeight(24);

        JPanel center = new JPanel(new BorderLayout());
        center.add(urlPanel, BorderLayout.NORTH);
        center.add(new JScrollPane(table), BorderLayout.CENTER);
        add(center, BorderLayout.CENTER);

        loadBtn.addActionListener(e -> loadUrls());
        chooseDir.addActionListener(e -> chooseDir());
        startBtn.addActionListener(e -> start());
        cancelBtn.addActionListener(e -> cancelSelected());
        removeBtn.addActionListener(e -> removeSelected());
        addUrlBtn.addActionListener(e -> addUrlFromField());

        urlField.addActionListener(e -> addUrlFromField());

        timer = new javax.swing.Timer(200, e -> refreshProgress());
        timer.start();

        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) {
                if (executor != null) executor.shutdownNow();
            }
        });
    }

    private void addUrlFromField() {
        String text = urlField.getText().trim();
        if (text.isEmpty()) return;

        String[] parts = text.split("[\\s;]+");
        int added = 0;
        for (String raw : parts) {
            String url = raw.trim();
            if (url.isEmpty()) continue;

            if (!(url.startsWith("http://") || url.startsWith("https://"))) {
                JOptionPane.showMessageDialog(this,
                        "URL должен начинаться с http:// или https://\n" + url,
                        "Некорректный URL", JOptionPane.WARNING_MESSAGE);
                continue;
            }

            model.addRow(new Object[]{url, "Ожидание", "0%", "-"});
            taskRows.add(tasks.size());
            tasks.add(null); // заполнится при старте
            added++;
        }

        if (added > 0) {
            urlField.setText("");
        }
    }

    private void removeSelected() {
        int row = table.getSelectedRow();
        if (row < 0) return;
        model.removeRow(row);
        if (row < tasks.size()) {
            tasks.remove(row);
            if (row < taskRows.size()) taskRows.remove(row);
        }
    }

    private void loadUrls() {
        JFileChooser fc = new JFileChooser(System.getProperty("user.dir"));
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;

        try {
            List<String> lines = Files.readAllLines(fc.getSelectedFile().toPath());
            model.setRowCount(0);
            tasks.clear();
            taskRows.clear();

            for (String line : lines) {
                String url = line.trim();
                if (url.isEmpty() || url.startsWith("#")) continue;
                model.addRow(new Object[]{url, "Ожидание", "0%", "-"});
                taskRows.add(tasks.size());
                tasks.add(null);
            }
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Ошибка чтения файла: " + ex.getMessage());
        }
    }

    private void chooseDir() {
        JFileChooser fc = new JFileChooser(dirField.getText());
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            dirField.setText(fc.getSelectedFile().getAbsolutePath());
        }
    }

    private void start() {
        if (model.getRowCount() == 0) {
            JOptionPane.showMessageDialog(this, "Сначала загрузите список URL или добавьте вручную");
            return;
        }

        Path outDir = Paths.get(dirField.getText());
        int threads = (Integer) threadsSpinner.getValue();
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();

        List<String> urls = new ArrayList<>();
        for (int i = 0; i < model.getRowCount(); i++) {
            urls.add((String) model.getValueAt(i, 0));
        }

        tasks.clear();
        taskRows.clear();
        for (int i = 0; i < urls.size(); i++) {
            tasks.add(new DownloadManager(urls.get(i), outDir, client));
            taskRows.add(i);
        }

        doneCount.set(0);
        executor = Executors.newFixedThreadPool(threads);

        for (DownloadManager t : tasks) {
            executor.submit(() -> {
                t.run();
                doneCount.incrementAndGet();
                if (doneCount.get() == tasks.size()) {
                    SwingUtilities.invokeLater(this::showReport);
                }
            });
        }
    }

    private void cancelSelected() {
        int row = table.getSelectedRow();
        if (row < 0) return;
        if (row < tasks.size() && tasks.get(row) != null) {
            tasks.get(row).cancel();
        }
    }

    private void refreshProgress() {
        for (int i = 0; i < tasks.size() && i < model.getRowCount(); i++) {
            DownloadManager t = tasks.get(i);
            if (t == null) continue;

            String statusText;
            switch (t.getStatus()) {
                case PENDING:   statusText = "Ожидание"; break;
                case RUNNING:   statusText = "Загрузка..."; break;
                case DONE:      statusText = "Готово"; break;
                case CANCELLED: statusText = "Отменено"; break;
                case FAILED:    statusText = "Ошибка: " + (t.getError() == null ? "?" : t.getError()); break;
                default:        statusText = "?";
            }

            String progress;
            if (t.getTotal() > 0) {
                int pct = (int) (100 * t.getDownloaded() / t.getTotal());
                progress = pct + "%";
            } else if (t.getStatus() == DownloadManager.Status.DONE) {
                progress = "100%";
            } else {
                progress = fmtBytes(t.getDownloaded());
            }

            String size = t.getTotal() > 0 ? fmtBytes(t.getTotal()) : "-";

            model.setValueAt(statusText, i, 1);
            model.setValueAt(progress, i, 2);
            model.setValueAt(size, i, 3);
        }
    }

    private void showReport() {
        long ok = tasks.stream().filter(t -> t.getStatus() == DownloadManager.Status.DONE).count();
        long cancel = tasks.stream().filter(t -> t.getStatus() == DownloadManager.Status.CANCELLED).count();
        long fail = tasks.stream().filter(t -> t.getStatus() == DownloadManager.Status.FAILED).count();

        String msg = String.format(
                "Загрузка завершена.%nУспешно: %d%nОтменено: %d%nОшибок: %d%nВсего: %d",
                ok, cancel, fail, tasks.size());
        JOptionPane.showMessageDialog(this, msg, "Отчёт", JOptionPane.INFORMATION_MESSAGE);
    }

    private static String fmtBytes(long b) {
        if (b < 1024) return b + " B";
        double kb = b / 1024.0;
        if (kb < 1024) return String.format("%.1f KB", kb);
        double mb = kb / 1024.0;
        return String.format("%.1f MB", mb);
    }
}