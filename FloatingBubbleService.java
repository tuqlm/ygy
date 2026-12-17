package com.example.dsd;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.app.NotificationCompat;

import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.nl.languageid.LanguageIdentification;
import com.google.mlkit.nl.languageid.LanguageIdentifier;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions;
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class FloatingBubbleService extends Service {

    private static final String CHANNEL_ID = "hyperos3_game_translator";
    private static final int NOTIFICATION_ID = 3003;
    private static final long AUTO_SCAN_INTERVAL_MS = 2500L;

    private WindowManager windowManager;
    private View bubbleView;
    private View subtitleView;
    private WindowManager.LayoutParams bubbleParams;
    private WindowManager.LayoutParams subtitleParams;

    private LinearLayout bubbleHead;
    private LinearLayout controlMenu;
    private TextView tvBubbleSub;
    private TextView tvSubtitleHeader;
    private TextView tvSubtitleText;

    private MediaProjection mediaProjection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private int screenWidth;
    private int screenHeight;
    private int screenDensity;

    private TextRecognizer textRecognizer;
    private LanguageIdentifier languageIdentifier;
    private final Map<String, Translator> translatorCache = new HashMap<>();

    private final Handler autoHandler = new Handler(Looper.getMainLooper());
    private boolean isAutoMode = true;
    private boolean isProcessing = false;
    private String lastCapturedText = "";

    private final MediaProjection.Callback projectionCallback = new MediaProjection.Callback() {
        @Override
        public void onStop() {
            super.onStop();
            autoHandler.post(() -> {
                isAutoMode = false;
                autoHandler.removeCallbacks(autoScanRunnable);
                if (tvBubbleSub != null) {
                    tvBubbleSub.setText("DỪNG");
                    tvBubbleSub.setTextColor(Color.parseColor("#FCA5A5"));
                }
                if (tvSubtitleHeader != null) {
                    tvSubtitleHeader.setText("[ĐÃ DỪNG CHIA SẺ MÀN HÌNH]");
                }
                if (tvSubtitleText != null) {
                    tvSubtitleText.setText("Quyền chia sẻ màn hình đã tắt. Hãy mở lại app Dịch Game HyperOS để cấp lại quyền.");
                }
            });
        }
    };

    private final Runnable autoScanRunnable = new Runnable() {
        @Override
        public void run() {
            if (isAutoMode && !isProcessing) {
                captureAndTranslateFrame();
            }
            if (isAutoMode) {
                autoHandler.postDelayed(this, AUTO_SCAN_INTERVAL_MS);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        startForegroundNotification();
        setupOverlays();
        languageIdentifier = LanguageIdentification.getClient();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            int resultCode = intent.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED);
            Intent data = intent.getParcelableExtra("DATA");
            int scriptMode = intent.getIntExtra("SCRIPT_MODE", 0);

            initRecognizer(scriptMode);

            if (resultCode == Activity.RESULT_OK && data != null) {
                cleanupProjection();

                MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                mediaProjection = mpm.getMediaProjection(resultCode, data);

                if (mediaProjection != null) {
                    mediaProjection.registerCallback(projectionCallback, autoHandler);
                    setupVirtualDisplay();

                    isAutoMode = true;
                    if (tvBubbleSub != null) {
                        tvBubbleSub.setText("BẬT");
                        tvBubbleSub.setTextColor(Color.parseColor("#86EFAC"));
                    }
                    autoHandler.removeCallbacks(autoScanRunnable);
                    autoHandler.postDelayed(autoScanRunnable, 1200);
                }
            }
        }
        return START_STICKY;
    }

    private void cleanupProjection() {
        if (virtualDisplay != null) {
            virtualDisplay.release();
            virtualDisplay = null;
        }
        if (imageReader != null) {
            imageReader.close();
            imageReader = null;
        }
        if (mediaProjection != null) {
            try {
                mediaProjection.unregisterCallback(projectionCallback);
                mediaProjection.stop();
            } catch (Exception ignored) {
            }
            mediaProjection = null;
        }
    }

    private void initRecognizer(int scriptMode) {
        if (textRecognizer != null) {
            textRecognizer.close();
        }
        switch (scriptMode) {
            case 1:
                textRecognizer = TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
                break;
            case 2:
                textRecognizer = TextRecognition.getClient(new JapaneseTextRecognizerOptions.Builder().build());
                break;
            case 3:
                textRecognizer = TextRecognition.getClient(new KoreanTextRecognizerOptions.Builder().build());
                break;
            default:
                textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
                break;
        }
    }

    private void startForegroundNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Dịch Game HyperOS 3",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Giữ bong bóng chia sẻ màn hình và dịch game chạy ngầm");
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }

        Intent openAppIntent = new Intent(this, MainActivity.class);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                this, 0, openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("Auto Dịch Game đang hoạt động")
                .setContentText("Đang chia sẻ màn hình để quét & dịch tự động sang Tiếng Việt")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .build();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void setupOverlays() {
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        DisplayMetrics metrics = new DisplayMetrics();
        windowManager.getDefaultDisplay().getRealMetrics(metrics);
        screenWidth = Math.max(360, metrics.widthPixels / 2);
        screenHeight = Math.max(640, metrics.heightPixels / 2);
        screenDensity = metrics.densityDpi;

        int layoutFlag = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;

        subtitleView = LayoutInflater.from(this).inflate(R.layout.layout_subtitle_overlay, null);
        tvSubtitleHeader = subtitleView.findViewById(R.id.tvSubtitleHeader);
        tvSubtitleText = subtitleView.findViewById(R.id.tvSubtitleText);

        subtitleParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                layoutFlag,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
        );
        subtitleParams.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        subtitleParams.y = 40;
        windowManager.addView(subtitleView, subtitleParams);

        bubbleView = LayoutInflater.from(this).inflate(R.layout.layout_floating_bubble, null);
        bubbleHead = bubbleView.findViewById(R.id.bubbleHead);
        controlMenu = bubbleView.findViewById(R.id.controlMenu);
        tvBubbleSub = bubbleView.findViewById(R.id.tvBubbleSub);

        Button btnToggleAuto = bubbleView.findViewById(R.id.btnToggleAuto);
        Button btnScanNow = bubbleView.findViewById(R.id.btnScanNow);
        Button btnToggleSubtitleBox = bubbleView.findViewById(R.id.btnToggleSubtitleBox);
        Button btnCloseMenu = bubbleView.findViewById(R.id.btnCloseMenu);

        bubbleParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                layoutFlag,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
        );
        bubbleParams.gravity = Gravity.TOP | Gravity.START;
        bubbleParams.x = 20;
        bubbleParams.y = 140;

        btnToggleAuto.setOnClickListener(v -> {
            if (mediaProjection == null) {
                Intent openMain = new Intent(this, MainActivity.class);
                openMain.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(openMain);
                return;
            }
            isAutoMode = !isAutoMode;
            if (isAutoMode) {
                tvBubbleSub.setText("BẬT");
                tvBubbleSub.setTextColor(Color.parseColor("#86EFAC"));
                btnToggleAuto.setText("Tạm dừng Auto-Dịch");
                autoHandler.removeCallbacks(autoScanRunnable);
                autoHandler.post(autoScanRunnable);
            } else {
                tvBubbleSub.setText("TẮT");
                tvBubbleSub.setTextColor(Color.parseColor("#FCA5A5"));
                btnToggleAuto.setText("Tiếp tục Auto-Dịch");
                autoHandler.removeCallbacks(autoScanRunnable);
            }
            controlMenu.setVisibility(View.GONE);
        });

        btnScanNow.setOnClickListener(v -> {
            if (mediaProjection == null) {
                Intent openMain = new Intent(this, MainActivity.class);
                openMain.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(openMain);
                return;
            }
            lastCapturedText = "";
            captureAndTranslateFrame();
            controlMenu.setVisibility(View.GONE);
        });

        btnToggleSubtitleBox.setOnClickListener(v -> {
            subtitleView.setVisibility(
                    subtitleView.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE
            );
            controlMenu.setVisibility(View.GONE);
        });

        btnCloseMenu.setOnClickListener(v -> controlMenu.setVisibility(View.GONE));

        bubbleHead.setOnTouchListener(new View.OnTouchListener() {
            private int initialX, initialY;
            private float initialTouchX, initialTouchY;
            private boolean isClick;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        initialX = bubbleParams.x;
                        initialY = bubbleParams.y;
                        initialTouchX = event.getRawX();
                        initialTouchY = event.getRawY();
                        isClick = true;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = (int) (event.getRawX() - initialTouchX);
                        int dy = (int) (event.getRawY() - initialTouchY);
                        if (Math.abs(dx) > 10 || Math.abs(dy) > 10) {
                            isClick = false;
                        }
                        bubbleParams.x = initialX + dx;
                        bubbleParams.y = initialY + dy;
                        windowManager.updateViewLayout(bubbleView, bubbleParams);
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (isClick) {
                            controlMenu.setVisibility(
                                    controlMenu.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE
                            );
                        }
                        return true;
                }
                return false;
            }
        });

        windowManager.addView(bubbleView, bubbleParams);
    }

    private void setupVirtualDisplay() {
        imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2);
        virtualDisplay = mediaProjection.createVirtualDisplay(
                "HyperOS3GameCapture",
                screenWidth,
                screenHeight,
                screenDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.getSurface(),
                null,
                autoHandler
        );
    }

    private void captureAndTranslateFrame() {
        if (imageReader == null || textRecognizer == null || mediaProjection == null) return;
        isProcessing = true;

        Image image = null;
        try {
            image = imageReader.acquireLatestImage();
            if (image == null) {
                isProcessing = false;
                return;
            }

            Image.Plane[] planes = image.getPlanes();
            ByteBuffer buffer = planes[0].getBuffer();
            int pixelStride = planes[0].getPixelStride();
            int rowStride = planes[0].getRowStride();
            int rowPadding = rowStride - pixelStride * screenWidth;

            Bitmap bitmap = Bitmap.createBitmap(
                    screenWidth + rowPadding / pixelStride,
                    screenHeight,
                    Bitmap.Config.ARGB_8888
            );
            bitmap.copyPixelsFromBuffer(buffer);
            image.close();
            image = null;

            int cropHeight = (int) (screenHeight * 0.78);
            Bitmap croppedBitmap = Bitmap.createBitmap(bitmap, 0, 0, screenWidth, cropHeight);
            bitmap.recycle();

            InputImage inputImage = InputImage.fromBitmap(croppedBitmap, 0);
            textRecognizer.process(inputImage)
                    .addOnSuccessListener(visionText -> {
                        croppedBitmap.recycle();
                        String rawText = visionText.getText().trim();
                        if (rawText.length() < 2) {
                            isProcessing = false;
                            return;
                        }
                        if (rawText.length() > 600) {
                            rawText = rawText.substring(0, 600);
                        }
                        if (rawText.equals(lastCapturedText)) {
                            isProcessing = false;
                            return;
                        }
                        lastCapturedText = rawText;
                        identifyAndTranslate(rawText);
                    })
                    .addOnFailureListener(e -> {
                        croppedBitmap.recycle();
                        isProcessing = false;
                    });

        } catch (Exception e) {
            if (image != null) image.close();
            isProcessing = false;
        }
    }

    private void identifyAndTranslate(final String text) {
        languageIdentifier.identifyLanguage(text)
                .addOnSuccessListener(languageCode -> {
                    String sourceLang = TranslateLanguage.ENGLISH;
                    if (!languageCode.equals("und")) {
                        String mapped = TranslateLanguage.fromLanguageTag(languageCode);
                        if (mapped != null) {
                            sourceLang = mapped;
                        }
                    }

                    if (sourceLang.equals(TranslateLanguage.VIETNAMESE)) {
                        tvSubtitleHeader.setText("[TIẾNG VIỆT]");
                        tvSubtitleText.setText(text);
                        isProcessing = false;
                        return;
                    }

                    final String langName = new Locale(sourceLang).getDisplayLanguage(new Locale("vi")).toUpperCase();
                    Translator translator = translatorCache.get(sourceLang);
                    if (translator == null) {
                        TranslatorOptions options = new TranslatorOptions.Builder()
                                .setSourceLanguage(sourceLang)
                                .setTargetLanguage(TranslateLanguage.VIETNAMESE)
                                .build();
                        translator = Translation.getClient(options);
                        translatorCache.put(sourceLang, translator);
                    }

                    final Translator activeTranslator = translator;
                    DownloadConditions conditions = new DownloadConditions.Builder().build();

                    activeTranslator.downloadModelIfNeeded(conditions)
                            .addOnSuccessListener(unused -> activeTranslator.translate(text)
                                    .addOnSuccessListener(translated -> {
                                        tvSubtitleHeader.setText("[AUTO DỊCH: " + langName + " -> VIỆT]");
                                        tvSubtitleText.setText(translated);
                                        isProcessing = false;
                                    })
                                    .addOnFailureListener(e -> isProcessing = false))
                            .addOnFailureListener(e -> {
                                tvSubtitleHeader.setText("[ĐANG TẢI GÓI NGÔN NGỮ " + langName + "...]");
                                isProcessing = false;
                            });
                })
                .addOnFailureListener(e -> isProcessing = false);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        isAutoMode = false;
        autoHandler.removeCallbacks(autoScanRunnable);
        cleanupProjection();
        if (textRecognizer != null) textRecognizer.close();
        for (Translator t : translatorCache.values()) {
            t.close();
        }
        if (bubbleView != null && windowManager != null) {
            windowManager.removeView(bubbleView);
        }
        if (subtitleView != null && windowManager != null) {
            windowManager.removeView(subtitleView);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
