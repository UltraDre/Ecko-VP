package com.ultradre.eckovp;

import android.Manifest;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.util.Base64;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ServiceWorkerController;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Native Android shell for the bundled Ecko VP web player. */
public final class MainActivity extends Activity {
    private static final String TAG = "EckoVP";
    private static final int PREFERRED_PORT = 43187;
    private static final int REQUEST_FILE_CHOOSER = 1001;
    private static final int REQUEST_CAMERA_PERMISSION = 1002;
    private static final int REQUEST_CREATE_DOCUMENT = 1003;
    private static final int MAX_BLOB_SAVE_BYTES = 8 * 1024 * 1024;
    private static final String APP_ORIGIN_HOST = "127.0.0.1";

    private static final String NATIVE_SUPPORT_SCRIPT =
            "(function(){\n" +
            "if(window.__eckoNativeSupportInstalled)return;\n" +
            "window.__eckoNativeSupportInstalled=true;\n" +
            "function syncAwake(){\n" +
            "  if(!window.EckoVPBridge)return;\n" +
            "  var playing=Array.prototype.some.call(document.querySelectorAll('audio,video'),function(m){return !m.paused&&!m.ended;});\n" +
            "  window.EckoVPBridge.keepScreenOn(playing);\n" +
            "}\n" +
            "document.addEventListener('play',syncAwake,true);\n" +
            "document.addEventListener('playing',syncAwake,true);\n" +
            "document.addEventListener('pause',syncAwake,true);\n" +
            "document.addEventListener('ended',syncAwake,true);\n" +
            "document.addEventListener('click',function(event){\n" +
            "  var link=event.target&&event.target.closest?event.target.closest('a[download]'):null;\n" +
            "  if(!link||!/^blob:/i.test(link.href)||!window.EckoVPBridge)return;\n" +
            "  event.preventDefault();event.stopImmediatePropagation();\n" +
            "  var name=link.download||'ecko-download';\n" +
            "  fetch(link.href).then(function(r){return r.blob();}).then(function(blob){\n" +
            "    if(blob.size>" + MAX_BLOB_SAVE_BYTES + "){window.EckoVPBridge.saveBlob(name,blob.type,'');return;}\n" +
            "    var reader=new FileReader();\n" +
            "    reader.onload=function(){var value=String(reader.result||'');var comma=value.indexOf(',');window.EckoVPBridge.saveBlob(name,blob.type,comma<0?'':value.slice(comma+1));};\n" +
            "    reader.onerror=function(){window.EckoVPBridge.saveBlob(name,blob.type,'');};\n" +
            "    reader.readAsDataURL(blob);\n" +
            "  }).catch(function(){window.EckoVPBridge.saveBlob(name,'application/octet-stream','');});\n" +
            "},true);\n" +
            "syncAwake();\n" +
            "})();";

    private WebView webView;
    private FrameLayout fullscreenContainer;
    private View fullscreenView;
    private WebChromeClient.CustomViewCallback fullscreenCallback;
    private ValueCallback<Uri[]> fileChooserCallback;
    private PermissionRequest pendingCameraRequest;
    private ServerSocket assetServer;
    private ExecutorService clientPool;
    private volatile boolean serverRunning;
    private int serverPort;
    private PendingSave pendingSave;
    private final Queue<PendingSave> saveQueue = new ArrayDeque<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.rgb(11, 16, 32));
        getWindow().setNavigationBarColor(Color.rgb(11, 16, 32));

        webView = new WebView(this);
        webView.setBackgroundColor(Color.rgb(11, 16, 32));
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        setContentView(webView);
        configureWebView();

        try {
            startAssetServer();
            webView.loadUrl("http://" + APP_ORIGIN_HOST + ":" + serverPort + "/");
        } catch (IOException error) {
            Toast.makeText(this, "Ecko VP could not start its local app server.", Toast.LENGTH_LONG).show();
        }
    }

    private void configureWebView() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
            ServiceWorkerController.getInstance().getServiceWorkerWebSettings().setAllowFileAccess(false);
            ServiceWorkerController.getInstance().getServiceWorkerWebSettings().setAllowContentAccess(false);
        }

        webView.addJavascriptInterface(new EckoBridge(), "EckoVPBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleNavigation(request.getUrl());
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (isAppUrl(Uri.parse(url))) {
                    view.evaluateJavascript(NATIVE_SUPPORT_SCRIPT, null);
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (!isAppUrl(Uri.parse(view.getUrl() == null ? "" : view.getUrl()))) {
                    callback.onReceiveValue(null);
                    return true;
                }
                launchFileChooser(callback, params);
                return true;
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                runOnUiThread(() -> handleWebPermissionRequest(request));
            }

            @Override
            public void onPermissionRequestCanceled(PermissionRequest request) {
                if (pendingCameraRequest == request) pendingCameraRequest = null;
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                showFullscreen(view, callback);
            }

            @Override
            public void onHideCustomView() {
                hideFullscreen();
            }
        });

        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) -> {
            try {
                Uri uri = Uri.parse(url);
                String scheme = uri.getScheme();
                if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return;
                DownloadManager manager = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                if (manager == null) return;
                DownloadManager.Request request = new DownloadManager.Request(uri);
                request.setTitle(android.webkit.URLUtil.guessFileName(url, contentDisposition, mimeType));
                request.setDescription("Downloading with Ecko VP");
                request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,
                        sanitizeFilename(android.webkit.URLUtil.guessFileName(url, contentDisposition, mimeType)));
                manager.enqueue(request);
            } catch (RuntimeException error) {
                Toast.makeText(this, "Could not start this download.", Toast.LENGTH_SHORT).show();
            }
        });

        CookieManager.getInstance().setAcceptCookie(true);
    }

    private boolean handleNavigation(Uri uri) {
        if (isAppUrl(uri) || "about".equalsIgnoreCase(uri.getScheme()) || "blob".equalsIgnoreCase(uri.getScheme())) {
            return false;
        }
        String scheme = uri.getScheme();
        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
            } catch (RuntimeException error) {
                Toast.makeText(this, "No browser is available to open that link.", Toast.LENGTH_SHORT).show();
            }
        }
        return true;
    }

    private boolean isAppUrl(Uri uri) {
        if (uri == null) return false;
        String host = uri.getHost();
        return "http".equalsIgnoreCase(uri.getScheme())
                && APP_ORIGIN_HOST.equalsIgnoreCase(host)
                && uri.getPort() == serverPort;
    }

    private void launchFileChooser(ValueCallback<Uri[]> callback, WebChromeClient.FileChooserParams params) {
        if (fileChooserCallback != null) fileChooserCallback.onReceiveValue(null);
        fileChooserCallback = callback;
        try {
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            picker.addCategory(Intent.CATEGORY_OPENABLE);
            picker.setType("*/*");
            picker.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,
                    params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE);
            picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(Intent.createChooser(picker, "Choose media or a subtitle"), REQUEST_FILE_CHOOSER);
        } catch (RuntimeException error) {
            fileChooserCallback = null;
            callback.onReceiveValue(null);
            Toast.makeText(this, "No file picker is available.", Toast.LENGTH_SHORT).show();
        }
    }

    private void handleWebPermissionRequest(PermissionRequest request) {
        if (!isAppUrl(request.getOrigin())) {
            request.deny();
            return;
        }
        boolean wantsCamera = false;
        for (String resource : request.getResources()) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)) {
                wantsCamera = true;
            } else {
                request.deny();
                return;
            }
        }
        if (!wantsCamera) {
            request.deny();
            return;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            request.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
            return;
        }
        if (pendingCameraRequest != null) pendingCameraRequest.deny();
        pendingCameraRequest = request;
        requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA_PERMISSION);
    }

    private void showFullscreen(View view, WebChromeClient.CustomViewCallback callback) {
        if (fullscreenView != null) {
            callback.onCustomViewHidden();
            return;
        }
        fullscreenView = view;
        fullscreenCallback = callback;
        fullscreenContainer = new FrameLayout(this);
        fullscreenContainer.setBackgroundColor(Color.BLACK);
        fullscreenContainer.addView(view, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(fullscreenContainer);
        setSystemBarsHidden(true);
    }

    private void hideFullscreen() {
        if (fullscreenView == null) return;
        if (fullscreenContainer != null) fullscreenContainer.removeView(fullscreenView);
        fullscreenView = null;
        fullscreenContainer = null;
        setContentView(webView);
        setSystemBarsHidden(false);
        WebChromeClient.CustomViewCallback callback = fullscreenCallback;
        fullscreenCallback = null;
        if (callback != null) callback.onCustomViewHidden();
    }

    private void setSystemBarsHidden(boolean hidden) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller == null) return;
            if (hidden) {
                controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            } else {
                controller.show(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            }
        }
    }

    private void startAssetServer() throws IOException {
        int rememberedPort = getPreferences(MODE_PRIVATE).getInt("asset_server_port", PREFERRED_PORT);
        ServerSocket socket = new ServerSocket();
        socket.setReuseAddress(true);
        try {
            socket.bind(new InetSocketAddress(InetAddress.getByName(APP_ORIGIN_HOST), rememberedPort));
        } catch (BindException occupied) {
            socket.close();
            socket = new ServerSocket();
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(InetAddress.getByName(APP_ORIGIN_HOST), 0));
        }

        assetServer = socket;
        serverPort = socket.getLocalPort();
        getPreferences(MODE_PRIVATE).edit().putInt("asset_server_port", serverPort).apply();
        serverRunning = true;
        clientPool = Executors.newFixedThreadPool(4);
        ServerSocket listeningSocket = socket;
        Thread acceptThread = new Thread(() -> {
            while (serverRunning) {
                try {
                    Socket client = listeningSocket.accept();
                    client.setSoTimeout(8000);
                    clientPool.execute(() -> serveAssetRequest(client));
                } catch (SocketException closed) {
                    break;
                } catch (IOException error) {
                    if (serverRunning) android.util.Log.w(TAG, "Local asset request failed", error);
                } catch (RuntimeException error) {
                    if (serverRunning) android.util.Log.w(TAG, "Could not schedule local asset request", error);
                }
            }
        }, "EckoVP-asset-server");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    private void serveAssetRequest(Socket socket) {
        try (Socket client = socket;
             BufferedInputStream input = new BufferedInputStream(client.getInputStream());
             BufferedOutputStream output = new BufferedOutputStream(client.getOutputStream())) {
            BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.ISO_8859_1));
            String requestLine = reader.readLine();
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] requestParts = requestLine.split(" ");
            if (requestParts.length < 2) {
                writeResponse(output, 400, "Bad Request", "text/plain; charset=utf-8", new byte[0], false);
                return;
            }
            String method = requestParts[0].toUpperCase(Locale.ROOT);
            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                        line.substring(colon + 1).trim());
            }
            if (!"GET".equals(method) && !"HEAD".equals(method)) {
                writeResponse(output, 405, "Method Not Allowed", "text/plain; charset=utf-8", new byte[0], false);
                return;
            }

            String path = normalizeAssetPath(requestParts[1]);
            if (path == null) {
                writeResponse(output, 400, "Bad Request", "text/plain; charset=utf-8", new byte[0], "HEAD".equals(method));
                return;
            }
            byte[] body;
            try (InputStream asset = getAssets().open("public/" + path);
                 ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[16 * 1024];
                int count;
                while ((count = asset.read(buffer)) != -1) bytes.write(buffer, 0, count);
                body = bytes.toByteArray();
            } catch (IOException missing) {
                writeResponse(output, 404, "Not Found", "text/plain; charset=utf-8", new byte[0], "HEAD".equals(method));
                return;
            }
            writeResponse(output, 200, "OK", contentType(path), body, "HEAD".equals(method));
        } catch (IOException ignored) {
            // A browser can close a request during navigation; there is no UI error to report.
        }
    }

    private String normalizeAssetPath(String rawTarget) {
        try {
            String rawPath = URI.create(rawTarget).getRawPath();
            if (rawPath == null) return null;
            String path = URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8");
            if (path.isEmpty() || "/".equals(path) || path.endsWith("/")) path += "index.html";
            if (path.startsWith("/")) path = path.substring(1);
            if (path.isEmpty() || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0) return null;
            for (String part : path.split("/")) {
                if (part.isEmpty() || ".".equals(part) || "..".equals(part)) return null;
            }
            return path;
        } catch (Exception invalidPath) {
            return null;
        }
    }

    private String contentType(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".html")) return "text/html; charset=utf-8";
        if (lower.endsWith(".css")) return "text/css; charset=utf-8";
        if (lower.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (lower.endsWith(".json") || lower.endsWith(".webmanifest")) return "application/json; charset=utf-8";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".ico")) return "image/x-icon";
        if (lower.endsWith(".wasm")) return "application/wasm";
        if (lower.endsWith(".binarypb") || lower.endsWith(".data")) return "application/octet-stream";
        if (lower.endsWith(".vtt")) return "text/vtt; charset=utf-8";
        if (lower.endsWith(".m3u8")) return "application/vnd.apple.mpegurl";
        if (lower.endsWith(".mpd")) return "application/dash+xml";
        if (lower.endsWith(".woff2")) return "font/woff2";
        if (lower.endsWith(".woff")) return "font/woff";
        if (lower.endsWith(".ttf")) return "font/ttf";
        return "application/octet-stream";
    }

    private void writeResponse(OutputStream output, int status, String reason, String mimeType,
                               byte[] body, boolean headOnly) throws IOException {
        String headers = "HTTP/1.1 " + status + " " + reason + "\r\n"
                + "Content-Type: " + mimeType + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-cache\r\n"
                + "Connection: close\r\n"
                + "X-Content-Type-Options: nosniff\r\n\r\n";
        output.write(headers.getBytes(StandardCharsets.ISO_8859_1));
        if (!headOnly && body.length > 0) output.write(body);
        output.flush();
    }

    private final class EckoBridge {
        @JavascriptInterface
        public void keepScreenOn(boolean keepOn) {
            runOnUiThread(() -> {
                if (webView != null) webView.setKeepScreenOn(keepOn);
            });
        }

        @JavascriptInterface
        public void saveBlob(String filename, String mimeType, String encodedBytes) {
            if (webView == null || !isAppUrl(Uri.parse(webView.getUrl() == null ? "" : webView.getUrl()))) return;
            if (encodedBytes == null || encodedBytes.isEmpty()
                    || encodedBytes.length() > (MAX_BLOB_SAVE_BYTES * 4L / 3L) + 16L) {
                showToast("This file could not be saved from the app.");
                return;
            }
            try {
                byte[] data = Base64.decode(encodedBytes, Base64.DEFAULT);
                if (data.length == 0 || data.length > MAX_BLOB_SAVE_BYTES) {
                    showToast("This download is larger than the supported file-save limit.");
                    return;
                }
                String safeName = sanitizeFilename(filename);
                String safeMime = mimeType == null || !mimeType.matches("[A-Za-z0-9.+_-]+/[A-Za-z0-9.+_-]+")
                        ? "application/octet-stream" : mimeType;
                PendingSave save = new PendingSave(safeName, safeMime, data);
                runOnUiThread(() -> queueDocumentSave(save));
            } catch (IllegalArgumentException invalidBase64) {
                showToast("This file could not be saved from the app.");
            }
        }
    }

    private void showToast(String message) {
        runOnUiThread(() -> Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show());
    }

    private void queueDocumentSave(PendingSave save) {
        if (pendingSave != null) {
            saveQueue.add(save);
            Toast.makeText(this, "The previous save is still open; this file is queued.", Toast.LENGTH_SHORT).show();
            return;
        }
        pendingSave = save;
        try {
            Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            create.addCategory(Intent.CATEGORY_OPENABLE);
            create.setType(save.mimeType);
            create.putExtra(Intent.EXTRA_TITLE, save.filename);
            create.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            startActivityForResult(create, REQUEST_CREATE_DOCUMENT);
        } catch (RuntimeException error) {
            pendingSave = null;
            Toast.makeText(this, "No location is available to save this file.", Toast.LENGTH_SHORT).show();
            startNextQueuedSave();
        }
    }

    private void startNextQueuedSave() {
        if (pendingSave == null && !saveQueue.isEmpty()) queueDocumentSave(saveQueue.remove());
    }

    private static String sanitizeFilename(String value) {
        String name = value == null ? "" : value.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) name = "ecko-download";
        if (name.length() > 120) name = name.substring(0, 120);
        return name;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_FILE_CHOOSER) {
            if (fileChooserCallback == null) return;
            Uri[] results = resultCode == RESULT_OK ? WebChromeClient.FileChooserParams.parseResult(resultCode, data) : null;
            if (results != null && data != null && data.getData() != null) {
                try {
                    getContentResolver().takePersistableUriPermission(data.getData(), Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (RuntimeException ignored) {
                    // Many document providers grant temporary access only.
                }
            }
            fileChooserCallback.onReceiveValue(results);
            fileChooserCallback = null;
            return;
        }
        if (requestCode == REQUEST_CREATE_DOCUMENT) {
            PendingSave save = pendingSave;
            pendingSave = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null && save != null) {
                try (OutputStream output = getContentResolver().openOutputStream(data.getData())) {
                    if (output == null) throw new IOException("Could not open the selected save location");
                    output.write(save.bytes);
                    Toast.makeText(this, "Saved " + save.filename, Toast.LENGTH_SHORT).show();
                } catch (IOException error) {
                    Toast.makeText(this, "Could not write the selected file.", Toast.LENGTH_LONG).show();
                }
            }
            startNextQueuedSave();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_CAMERA_PERMISSION) return;
        PermissionRequest request = pendingCameraRequest;
        pendingCameraRequest = null;
        if (request == null) return;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED && isAppUrl(request.getOrigin())) {
            request.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
        } else {
            request.deny();
        }
    }

    @Override
    public void onBackPressed() {
        if (fullscreenView != null) {
            hideFullscreen();
        } else if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            webView.setKeepScreenOn(false);
            webView.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
            if (isAppUrl(Uri.parse(webView.getUrl() == null ? "" : webView.getUrl()))) {
                webView.evaluateJavascript(NATIVE_SUPPORT_SCRIPT, null);
            }
        }
    }

    @Override
    protected void onDestroy() {
        if (fileChooserCallback != null) {
            fileChooserCallback.onReceiveValue(null);
            fileChooserCallback = null;
        }
        if (pendingCameraRequest != null) {
            pendingCameraRequest.deny();
            pendingCameraRequest = null;
        }
        serverRunning = false;
        if (assetServer != null) {
            try { assetServer.close(); } catch (IOException ignored) { }
            assetServer = null;
        }
        if (clientPool != null) {
            clientPool.shutdownNow();
            clientPool = null;
        }
        if (webView != null) {
            webView.stopLoading();
            webView.removeJavascriptInterface("EckoVPBridge");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    private static final class PendingSave {
        final String filename;
        final String mimeType;
        final byte[] bytes;

        PendingSave(String filename, String mimeType, byte[] bytes) {
            this.filename = filename;
            this.mimeType = mimeType;
            this.bytes = bytes;
        }
    }
}
