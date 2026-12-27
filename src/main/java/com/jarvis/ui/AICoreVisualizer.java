package com.jarvis.ui;

import com.jarvis.model.AssistantState;
import javafx.animation.AnimationTimer;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;
import javafx.scene.shape.ArcType;
import javafx.scene.text.Font;
import javafx.scene.text.TextAlignment;

/**
 * Aerospace circular AI Core & waveform visualizer.
 * Reacts directly to actual AssistantState (IDLE, LISTENING, PROCESSING, SPEAKING, EXECUTING, ERROR, OFFLINE)
 * and live audio RMS amplitude with smooth exponential damping — settles to a static standby state when IDLE.
 */
public class AICoreVisualizer extends Canvas {

    private volatile AssistantState currentState = AssistantState.IDLE;
    private volatile String subtitleTelemetry = "STANDBY";
    private volatile double targetAmplitude = 0.0;
    private double smoothedAmplitude = 0.0;
    private double phaseRadians = 0.0;
    private final AnimationTimer timer;

    public AICoreVisualizer(double width, double height) {
        super(width, height);
        setAccessibleText("J.A.R.V.I.S AI Core State and Voice Waveform Visualizer");
        this.timer = new AnimationTimer() {
            @Override
            public void handle(long now) {
                tickAndRender();
            }
        };
        renderFrame();
    }

    public void setAssistantState(AssistantState state) {
        if (state == null) {
            return;
        }
        this.currentState = state;
        updateTimerLifecycle();
        renderFrame();
    }

    public AssistantState assistantState() {
        return currentState;
    }

    public void setSubtitleTelemetry(String subtitle) {
        this.subtitleTelemetry = (subtitle == null || subtitle.isBlank()) ? "STANDBY" : subtitle.trim();
        renderFrame();
    }

    public void setAudioAmplitude(double rms) {
        this.targetAmplitude = Math.max(0.0, Math.min(1.0, rms));
        updateTimerLifecycle();
        renderFrame();
    }

    private void updateTimerLifecycle() {
        boolean shouldAnimate = currentState == AssistantState.LISTENING
                || currentState == AssistantState.PROCESSING
                || currentState == AssistantState.SPEAKING
                || currentState == AssistantState.EXECUTING
                || targetAmplitude > 0.008
                || smoothedAmplitude > 0.008;
        if (shouldAnimate) {
            timer.start();
        } else {
            smoothedAmplitude = 0.0;
            timer.stop();
        }
    }

    private void tickAndRender() {
        smoothedAmplitude += (targetAmplitude - smoothedAmplitude) * 0.28;
        double speed = switch (currentState) {
            case PROCESSING, EXECUTING -> 0.062;
            case SPEAKING -> 0.044;
            case LISTENING -> 0.028 + (smoothedAmplitude * 0.085);
            default -> 0.0;
        };
        phaseRadians = (phaseRadians + speed) % (Math.PI * 2.0);
        if (currentState == AssistantState.IDLE && targetAmplitude <= 0.008 && smoothedAmplitude <= 0.008) {
            smoothedAmplitude = 0.0;
            timer.stop();
        }
        renderFrame();
    }

    public final void renderFrame() {
        GraphicsContext gc = getGraphicsContext2D();
        double w = getWidth();
        double h = getHeight();
        double cx = w / 2.0;
        double cy = h / 2.0;
        double baseRadius = Math.min(w, h) * 0.34;

        gc.clearRect(0, 0, w, h);

        // Precision technical crosshair & azimuth ticks
        gc.setStroke(Color.web("#203347", 0.42));
        gc.setLineWidth(1.0);
        gc.strokeLine(cx - baseRadius * 1.36, cy, cx + baseRadius * 1.36, cy);
        gc.strokeLine(cx, cy - baseRadius * 1.36, cx, cy + baseRadius * 1.36);

        double outerTickR = baseRadius * 1.24;
        for (int deg = 0; deg < 360; deg += 10) {
            double rad = Math.toRadians(deg);
            double tickLen = (deg % 30 == 0) ? 7.0 : 3.5;
            gc.strokeLine(
                    cx + Math.cos(rad) * outerTickR,
                    cy + Math.sin(rad) * outerTickR,
                    cx + Math.cos(rad) * (outerTickR + tickLen),
                    cy + Math.sin(rad) * (outerTickR + tickLen)
            );
        }

        Color primaryColor = stateColor(currentState);

        // Outer precision telemetry ring
        gc.setStroke(Color.web("#203347", 0.92));
        gc.setLineWidth(1.5);
        gc.strokeOval(cx - baseRadius * 1.18, cy - baseRadius * 1.18, baseRadius * 2.36, baseRadius * 2.36);

        // Segmented orbital arcs reacting to state rotation
        gc.setStroke(primaryColor.deriveColor(0, 1, 1, 0.88));
        gc.setLineWidth(2.6);
        double degOffset = Math.toDegrees(phaseRadians);
        for (int i = 0; i < 3; i++) {
            double startAngle = degOffset + (i * 120.0);
            gc.strokeArc(cx - baseRadius, cy - baseRadius, baseRadius * 2, baseRadius * 2, startAngle, 68, ArcType.OPEN);
        }

        // Counter-rotating inner technical arc
        gc.setStroke(Color.web("#328FCB", 0.78));
        gc.setLineWidth(1.8);
        double innerR = baseRadius * 0.78;
        for (int i = 0; i < 4; i++) {
            double startAngle = -degOffset * 1.3 + (i * 90.0);
            gc.strokeArc(cx - innerR, cy - innerR, innerR * 2, innerR * 2, startAngle, 48, ArcType.OPEN);
        }

        // Circular waveform ring driven by actual microphone RMS or active speech/processing envelope
        double waveR = baseRadius * 0.56;
        int spokes = 56;
        gc.setStroke(primaryColor);
        gc.setLineWidth(1.8);
        for (int i = 0; i < spokes; i++) {
            double theta = (Math.PI * 2.0 * i) / spokes;
            double dynamicAmp = computeSpokeExcursion(i, theta);
            gc.strokeLine(
                    cx + Math.cos(theta) * waveR,
                    cy + Math.sin(theta) * waveR,
                    cx + Math.cos(theta) * (waveR + dynamicAmp),
                    cy + Math.sin(theta) * (waveR + dynamicAmp)
            );
        }

        // Central core nucleus & status readout
        double coreR = baseRadius * 0.43;
        gc.setFill(Color.web("#0D1420"));
        gc.fillOval(cx - coreR, cy - coreR, coreR * 2, coreR * 2);
        gc.setStroke(primaryColor);
        gc.setLineWidth(1.7);
        gc.strokeOval(cx - coreR, cy - coreR, coreR * 2, coreR * 2);

        gc.setFill(Color.web("#EAF5FF"));
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setFont(Font.font("SansSerif", 13));
        gc.fillText("J.A.R.V.I.S", cx, cy - 8);

        gc.setFill(primaryColor);
        gc.setFont(Font.font("SansSerif", 11));
        gc.fillText(currentState.label().toUpperCase(), cx, cy + 8);

        gc.setFill(Color.web("#8FA8BA"));
        gc.setFont(Font.font("SansSerif", 9.5));
        String compactSub = subtitleTelemetry.length() > 18 ? subtitleTelemetry.substring(0, 18) : subtitleTelemetry;
        gc.fillText(compactSub, cx, cy + 23);
    }

    private double computeSpokeExcursion(int idx, double theta) {
        return switch (currentState) {
            case LISTENING -> 3.0 + (smoothedAmplitude * 36.0 * (0.5 + 0.5 * Math.sin(theta * 5 + phaseRadians * 3)));
            case SPEAKING -> 4.0 + (12.5 * Math.abs(Math.sin(theta * 4 + phaseRadians * 4)));
            case PROCESSING, EXECUTING -> 3.0 + (7.5 * Math.abs(Math.cos(theta * 3 - phaseRadians * 2)));
            case ERROR, OFFLINE, CANCELLING, CANCELLED -> (idx % 2 == 0) ? 4.5 : 2.0;
            case IDLE -> 2.0 + (smoothedAmplitude * 18.0);
        };
    }

    private Color stateColor(AssistantState state) {
        return switch (state) {
            case IDLE -> Color.web("#328FCB");
            case LISTENING -> Color.web("#69D9FF");
            case PROCESSING -> Color.web("#A2ECFF");
            case SPEAKING -> Color.web("#63D9A1");
            case EXECUTING -> Color.web("#E9C16D");
            case ERROR -> Color.web("#E47777");
            case OFFLINE, CANCELLED -> Color.web("#8FA8BA");
            case CANCELLING -> Color.web("#E9C16D");
        };
    }
}
