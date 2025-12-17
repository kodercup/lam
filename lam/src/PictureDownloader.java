import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;


interface UrlSource {
    List<String> getUrls() throws IOException;

    static UrlSource console(Scanner scanner) {
        return () -> {
            System.out.println("Введите URL изображений (пустая строка для завершения):");
            List<String> urls = new ArrayList<>();
            while (true) {
                System.out.print("URL: ");
                String line = scanner.nextLine().trim();
                if (line.isEmpty()) break;
                urls.add(line);
            }
            return urls;
        };
    }

    static UrlSource file(String filename) {
        return () -> {
            try (BufferedReader reader = Files.newBufferedReader(Paths.get(filename))) {
                return reader.lines()
                        .filter(line -> !line.trim().isEmpty())
                        .collect(Collectors.toList());
            }
        };
    }

    static UrlSource predefined(List<String> urls) {
        return () -> new ArrayList<>(urls);
    }
}


interface UrlValidator {
    boolean isValid(String url);

    static UrlValidator imageValidator() {
        Set<String> imageExtensions = Set.of("jpg", "jpeg", "png", "gif", "bmp", "webp");
        return url -> {
            try {
                String path = new URL(url).getPath().toLowerCase();
                return imageExtensions.stream().anyMatch(path::endsWith);
            } catch (MalformedURLException e) {
                return false;
            }
        };
    }
}


interface DownloadHandler {
    void download(String url, Path destination) throws IOException;

    static DownloadHandler defaultHandler() {
        return (url, destination) -> {
            System.out.printf("Загрузка: %s в %s%n", url, destination);

            HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setRequestProperty("User-Agent", "Mozilla/5.0");
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(30000);

            try (InputStream in = connection.getInputStream();
                 OutputStream out = Files.newOutputStream(destination)) {

                byte[] buffer = new byte[8192];
                int bytesRead;
                long totalBytes = 0;

                while ((bytesRead = in.read(buffer)) != -1) {
                    out.write(buffer, 0, bytesRead);
                    totalBytes += bytesRead;


                    if (connection.getContentLength() > 100_000) {
                        showProgress(totalBytes, connection.getContentLength());
                    }
                }

                System.out.printf("✓ Загружено: %s (%.2f KB)%n",
                        destination.getFileName(), totalBytes / 1024.0);
            }
        };
    }

    private static void showProgress(long downloaded, long total) {
        int percent = total > 0 ? (int)(downloaded * 100 / total) : 0;
        int bars = percent / 2;
        String progressBar = "[" + "=".repeat(bars) + " ".repeat(50 - bars) + "]";
        System.out.printf("\r%s %d%%", progressBar, percent);
        if (downloaded >= total) System.out.println();
    }
}


class DownloadManager {
    private final ExecutorService executor;
    private final UrlValidator validator;
    private final DownloadHandler handler;
    private final Path downloadDir;

    public DownloadManager(UrlValidator validator, DownloadHandler handler,
                           Path downloadDir, int maxConcurrentDownloads) {
        this.validator = validator;
        this.handler = handler;
        this.downloadDir = downloadDir;
        this.executor = Executors.newFixedThreadPool(maxConcurrentDownloads);

        try {
            Files.createDirectories(downloadDir);
        } catch (IOException e) {
            throw new RuntimeException("Не удалось создать директорию для загрузок", e);
        }
    }

    public CompletableFuture<Void> downloadAll(List<String> urls) {
        List<CompletableFuture<Void>> futures = urls.stream()
                .filter(validator::isValid)
                .map(this::downloadAsync)
                .collect(Collectors.toList());

        return CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]));
    }

    private CompletableFuture<Void> downloadAsync(String url) {
        return CompletableFuture.runAsync(() -> {
            try {
                String filename = extractFilename(url);
                Path destination = downloadDir.resolve(filename);
                handler.download(url, destination);
            } catch (Exception e) {
                System.err.printf("✗ Ошибка загрузки %s: %s%n", url, e.getMessage());
            }
        }, executor);
    }

    private String extractFilename(String url) {
        try {
            String path = new URL(url).getPath();
            String name = path.substring(path.lastIndexOf('/') + 1);


            if (name.isEmpty() || !name.contains(".")) {
                name = "image_" + UUID.randomUUID().toString().substring(0, 8) + ".jpg";
            }

            return name;
        } catch (MalformedURLException e) {
            return "image_" + UUID.randomUUID() + ".jpg";
        }
    }

    public void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(60, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}


class AppConfig {
    private final UrlSource urlSource;
    private final Path downloadDir;
    private final int maxConcurrentDownloads;
    private final UrlValidator validator;
    private final DownloadHandler handler;

    private AppConfig(Builder builder) {
        this.urlSource = builder.urlSource;
        this.downloadDir = builder.downloadDir;
        this.maxConcurrentDownloads = builder.maxConcurrentDownloads;
        this.validator = builder.validator;
        this.handler = builder.handler;
    }

    public static class Builder {
        private UrlSource urlSource;
        private Path downloadDir = Paths.get("downloads");
        private int maxConcurrentDownloads = 3;
        private UrlValidator validator = UrlValidator.imageValidator();
        private DownloadHandler handler = DownloadHandler.defaultHandler();

        public Builder urlSource(UrlSource urlSource) {
            this.urlSource = urlSource;
            return this;
        }

        public Builder downloadDir(String dir) {
            this.downloadDir = Paths.get(dir);
            return this;
        }

        public Builder maxConcurrentDownloads(int max) {
            this.maxConcurrentDownloads = max;
            return this;
        }

        public Builder validator(UrlValidator validator) {
            this.validator = validator;
            return this;
        }

        public Builder handler(DownloadHandler handler) {
            this.handler = handler;
            return this;
        }

        public AppConfig build() {
            if (urlSource == null) {
                throw new IllegalStateException("UrlSource не указан");
            }
            return new AppConfig(this);
        }
    }


    public UrlSource getUrlSource() { return urlSource; }
    public Path getDownloadDir() { return downloadDir; }
    public int getMaxConcurrentDownloads() { return maxConcurrentDownloads; }
    public UrlValidator getValidator() { return validator; }
    public DownloadHandler getHandler() { return handler; }
}


public class PictureDownloader {
    private static final Scanner scanner = new Scanner(System.in);

    public static void main(String[] args) {
        try {
            AppConfig config = configureApp();
            runDownloader(config);
        } catch (Exception e) {
            System.err.println("Фатальная ошибка: " + e.getMessage());
            e.printStackTrace();
        } finally {
            scanner.close();
        }
    }

    private static AppConfig configureApp() {
        System.out.println("=== Конфигурация загрузчика изображений ===");


        System.out.println("Выберите источник URL:");
        System.out.println("1 - Ввод с клавиатуры");
        System.out.println("2 - Чтение из файла");
        System.out.println("3 - Демо-режим (тестовые изображения)");

        UrlSource urlSource;
        switch (scanner.nextLine().trim()) {
            case "1":
                urlSource = UrlSource.console(scanner);
                break;
            case "2":
                System.out.print("Введите имя файла: ");
                urlSource = UrlSource.file(scanner.nextLine().trim());
                break;
            case "3":
                urlSource = UrlSource.predefined(Arrays.asList(
                        "https://images.unsplash.com/photo-1506744038136-46273834b3fb",
                        "https://images.unsplash.com/photo-1519681393784-d120267933ba",
                        "https://images.unsplash.com/photo-1501785888041-af3ef285b470"
                ));
                break;
            default:
                throw new IllegalArgumentException("Неверный выбор");
        }


        System.out.print("Директория для загрузки [downloads]: ");
        String dir = scanner.nextLine().trim();

        System.out.print("Максимальное количество одновременных загрузок [3]: ");
        String threads = scanner.nextLine().trim();


        AppConfig.Builder builder = new AppConfig.Builder()
                .urlSource(urlSource);

        if (!dir.isEmpty()) builder.downloadDir(dir);
        if (!threads.isEmpty()) builder.maxConcurrentDownloads(Integer.parseInt(threads));

        return builder.build();
    }

    private static void runDownloader(AppConfig config) throws Exception {
        System.out.println("\n=== Начало загрузки ===");


        List<String> urls = config.getUrlSource().getUrls();
        System.out.printf("Найдено URL: %d%n", urls.size());


        DownloadManager manager = new DownloadManager(
                config.getValidator(),
                config.getHandler(),
                config.getDownloadDir(),
                config.getMaxConcurrentDownloads()
        );

        long startTime = System.currentTimeMillis();

        try {

            CompletableFuture<Void> allDownloads = manager.downloadAll(urls);
            allDownloads.get(5, TimeUnit.MINUTES); 

            long elapsedTime = System.currentTimeMillis() - startTime;
            System.out.printf("\n✓ Все загрузки завершены за %.2f секунд%n", elapsedTime / 1000.0);

        } finally {
            manager.shutdown();
        }


        try (Stream<Path> files = Files.list(config.getDownloadDir())) {
            long count = files.count();
            System.out.printf("Файлов в директории: %d%n", count);
        }
    }


    static class TestRunner {
        public static void main(String[] args) throws Exception {

            AppConfig testConfig = new AppConfig.Builder()
                    .urlSource(UrlSource.predefined(Arrays.asList(
                            "https://picsum.photos/200/300",
                            "https://picsum.photos/400/300",
                            "https://picsum.photos/500/300"
                    )))
                    .downloadDir("test_downloads")
                    .maxConcurrentDownloads(2)
                    .build();

            runDownloader(testConfig);
        }
    }
}