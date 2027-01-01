package io.github.abdurazaaqmohammed.feature.arm64;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.codehasan.colorpicker.extensions.Extensions;

/**
 * Interactive offline Control-Flow Graph (Flow Chart) viewer for ARM64 / ARM32 functions.
 * Splits instructions into basic blocks, classifies conditional/unconditional/return edges,
 * renders a zoomable flowchart on Canvas, supports tapping blocks to inspect full asm, and
 * exports Graphviz DOT text.
 */
public final class Arm64CfgDialog {

    private static final int MAX_BLOCKS = 120;
    private static final int MAX_LINES_PER_CARD = 8;
    private static final Pattern HEX_TARGET_PATTERN = Pattern.compile("(?:^|[,\\s#])0x([0-9a-fA-F]{3,16})\\b");

    private Arm64CfgDialog() {}

    static final class BasicBlock {
        final int id;
        final long startAddr;
        long endAddr;
        final List<Arm64Instruction> instructions = new ArrayList<>();
        final List<Edge> edges = new ArrayList<>();
        boolean isEntry;
        boolean isExit;
        int layer;
        float x, y, w, h;

        BasicBlock(int id, long startAddr) {
            this.id = id;
            this.startAddr = startAddr;
            this.endAddr = startAddr;
        }
    }

    static final class Edge {
        static final int KIND_UNCOND = 0;
        static final int KIND_TRUE = 1;
        static final int KIND_FALSE = 2;

        final BasicBlock from;
        final BasicBlock to;
        final int kind;

        Edge(BasicBlock from, BasicBlock to, int kind) {
            this.from = from;
            this.to = to;
            this.kind = kind;
        }
    }

    public static void show(Activity activity, Arm64Function function, List<Arm64Instruction> instructions) {
        if (activity == null || function == null || instructions == null || instructions.isEmpty()) {
            if (activity != null) Extensions.showMessage(activity, "Disassemble a function first");
            return;
        }
        List<Arm64Instruction> snapshot = new ArrayList<>(instructions);
        List<BasicBlock> blocks = buildCfg(snapshot);
        if (blocks.isEmpty()) {
            Extensions.showMessage(activity, "No basic blocks found");
            return;
        }

        boolean dark = isDarkTheme(activity);
        float density = activity.getResources().getDisplayMetrics().density;

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(10 * density);
        root.setPadding(pad, Math.round(6 * density), pad, Math.round(4 * density));

        // Summary + legend bar
        int edgeCount = 0;
        for (BasicBlock b : blocks) edgeCount += b.edges.size();
        TextView infoTv = new TextView(activity);
        infoTv.setText(String.format(Locale.ROOT,
                "%s  |  %d blocks · %d edges · %d instrs\nGreen = True/Taken · Red = False · Blue = Jump  (Tap any block)",
                function.getFormattedAddress(), blocks.size(), edgeCount, snapshot.size()));
        infoTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        infoTv.setTextColor(dark ? 0xFFCBD5E1 : 0xFF334155);
        infoTv.setPadding(0, 0, 0, Math.round(6 * density));
        root.addView(infoTv);

        // Zoom controls
        LinearLayout controls = new LinearLayout(activity);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER_VERTICAL);

        final CfgCanvasView canvasView = new CfgCanvasView(activity, blocks, dark);
        TextView zoomLabel = new TextView(activity);
        zoomLabel.setText("100%");
        zoomLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        zoomLabel.setPadding(Math.round(8 * density), 0, Math.round(8 * density), 0);

        MaterialButton btnZoomOut = compactBtn(activity, "−");
        MaterialButton btnZoomReset = compactBtn(activity, "Fit");
        MaterialButton btnZoomIn = compactBtn(activity, "+");
        MaterialButton btnCopyDot = compactBtn(activity, "Copy DOT");

        btnZoomOut.setOnClickListener(v -> {
            canvasView.setScale(canvasView.scale - 0.15f);
            zoomLabel.setText(Math.round(canvasView.scale * 100) + "%");
        });
        btnZoomReset.setOnClickListener(v -> {
            canvasView.setScale(1.0f);
            zoomLabel.setText("100%");
        });
        btnZoomIn.setOnClickListener(v -> {
            canvasView.setScale(canvasView.scale + 0.15f);
            zoomLabel.setText(Math.round(canvasView.scale * 100) + "%");
        });
        btnCopyDot.setOnClickListener(v -> {
            String dot = toGraphvizDot(function, blocks);
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("CFG DOT", dot));
            Extensions.showMessage(activity, "Copied Graphviz DOT (" + blocks.size() + " blocks)");
        });

        controls.addView(btnZoomOut);
        controls.addView(zoomLabel);
        controls.addView(btnZoomIn);
        controls.addView(btnZoomReset);
        View spacer = new View(activity);
        controls.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        controls.addView(btnCopyDot);
        root.addView(controls);

        // Two-way scrollable canvas
        ScrollView vScroll = new ScrollView(activity);
        HorizontalScrollView hScroll = new HorizontalScrollView(activity);
        hScroll.setFillViewport(true);
        hScroll.addView(canvasView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        vScroll.addView(hScroll, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        int maxH = Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.62f);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, maxH);
        scrollLp.topMargin = Math.round(6 * density);
        root.addView(vScroll, scrollLp);

        canvasView.setOnScaleChangedListener(s -> zoomLabel.setText(Math.round(s * 100) + "%"));
        canvasView.setOnBlockClickListener(block -> showBlockDetailDialog(activity, block));

        new MaterialAlertDialogBuilder(activity)
                .setTitle("Flow Chart — " + function.getDisplayName())
                .setView(root)
                .setPositiveButton("Close", null)
                .show();
    }

    private static MaterialButton compactBtn(Context ctx, String label) {
        MaterialButton b = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        float d = ctx.getResources().getDisplayMetrics().density;
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(Math.round(10 * d), Math.round(4 * d), Math.round(10 * d), Math.round(4 * d));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = Math.round(4 * d);
        b.setLayoutParams(lp);
        return b;
    }

    private static void showBlockDetailDialog(Activity activity, BasicBlock block) {
        StringBuilder sb = new StringBuilder();
        for (Arm64Instruction inst : block.instructions) {
            String asm = inst.fullAsm != null ? inst.fullAsm : (inst.mnemonic != null ? inst.mnemonic : "");
            String hint = beginnerHint(inst);
            if (hint != null) {
                sb.append(String.format(Locale.ROOT, "0x%08X  %s   // %s\n", inst.address, asm, hint));
            } else {
                sb.append(String.format(Locale.ROOT, "0x%08X  %s\n", inst.address, asm));
            }
        }
        String text = sb.toString().trim();
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTextIsSelectable(true);
        int p = Math.round(14 * activity.getResources().getDisplayMetrics().density);
        tv.setPadding(p, p, p, p);
        ScrollView sv = new ScrollView(activity);
        sv.addView(tv);

        String tag = block.isEntry ? " · ENTRY" : (block.isExit ? " · EXIT" : "");
        new MaterialAlertDialogBuilder(activity)
                .setTitle(String.format(Locale.ROOT, "Block B%d%s (0x%08X)", block.id, tag, block.startAddr))
                .setView(sv)
                .setNeutralButton("Copy Block", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("CFG Block", text));
                    Extensions.showMessage(activity, "Copied Block B" + block.id);
                })
                .setPositiveButton("OK", null)
                .show();
    }

    static List<BasicBlock> buildCfg(List<Arm64Instruction> instrs) {
        if (instrs.isEmpty()) return Collections.emptyList();
        Map<Long, Integer> addrToIdx = new LinkedHashMap<>();
        for (int i = 0; i < instrs.size(); i++) {
            addrToIdx.put(instrs.get(i).address, i);
        }

        Set<Integer> leaders = new LinkedHashSet<>();
        leaders.add(0);
        for (int i = 0; i < instrs.size(); i++) {
            Arm64Instruction inst = instrs.get(i);
            int kind = classifyControl(inst);
            if (kind == 0) continue;
            if (kind == 1 || kind == 2) {
                long target = parseBranchTarget(inst);
                Integer targetIdx = addrToIdx.get(target);
                if (targetIdx != null) leaders.add(targetIdx);
            }
            if (i + 1 < instrs.size()) leaders.add(i + 1);
        }

        List<Integer> sortedLeaders = new ArrayList<>(leaders);
        Collections.sort(sortedLeaders);
        if (sortedLeaders.size() > MAX_BLOCKS) {
            sortedLeaders = sortedLeaders.subList(0, MAX_BLOCKS);
        }

        List<BasicBlock> blocks = new ArrayList<>();
        Map<Long, BasicBlock> addrToBlock = new LinkedHashMap<>();
        for (int bi = 0; bi < sortedLeaders.size(); bi++) {
            int start = sortedLeaders.get(bi);
            int end = (bi + 1 < sortedLeaders.size()) ? sortedLeaders.get(bi + 1) : instrs.size();
            if (start >= end) continue;
            BasicBlock block = new BasicBlock(bi, instrs.get(start).address);
            if (bi == 0) block.isEntry = true;
            for (int k = start; k < end; k++) {
                Arm64Instruction ins = instrs.get(k);
                block.instructions.add(ins);
                block.endAddr = ins.address;
            }
            blocks.add(block);
            addrToBlock.put(block.startAddr, block);
        }

        for (int bi = 0; bi < blocks.size(); bi++) {
            BasicBlock block = blocks.get(bi);
            Arm64Instruction last = block.instructions.get(block.instructions.size() - 1);
            int kind = classifyControl(last);
            BasicBlock fallthrough = (bi + 1 < blocks.size()) ? blocks.get(bi + 1) : null;
            if (kind == 3) {
                block.isExit = true;
            } else if (kind == 1) {
                long target = parseBranchTarget(last);
                BasicBlock tb = addrToBlock.get(target);
                if (tb != null) block.edges.add(new Edge(block, tb, Edge.KIND_UNCOND));
            } else if (kind == 2) {
                long target = parseBranchTarget(last);
                BasicBlock tb = addrToBlock.get(target);
                if (tb != null) block.edges.add(new Edge(block, tb, Edge.KIND_TRUE));
                if (fallthrough != null) block.edges.add(new Edge(block, fallthrough, Edge.KIND_FALSE));
            } else if (fallthrough != null) {
                block.edges.add(new Edge(block, fallthrough, Edge.KIND_UNCOND));
            }
        }
        return blocks;
    }

    /** 0 = normal, 1 = unconditional branch, 2 = conditional branch, 3 = return / indirect exit */
    private static int classifyControl(Arm64Instruction inst) {
        if (inst == null || inst.mnemonic == null) return 0;
        String m = inst.mnemonic.trim().toLowerCase(Locale.ROOT);
        String asm = inst.fullAsm != null ? inst.fullAsm.trim().toLowerCase(Locale.ROOT) : m;
        if (m.equals("ret") || m.equals("retaa") || m.equals("retab") || m.equals("br")
                || m.equals("braa") || m.equals("brab") || m.equals("udf") || m.equals("brk")) {
            return 3;
        }
        if (m.equals("bx") && asm.contains("lr")) return 3;
        if (m.equals("pop") && asm.contains("pc")) return 3;
        if (m.equals("bl") || m.equals("blr") || m.equals("blx")) return 0; // calls return to next line
        if (m.equals("b") || m.equals("bal")) return 1;
        if (m.startsWith("b.") || m.startsWith("cbz") || m.startsWith("cbnz")
                || m.startsWith("tbz") || m.startsWith("tbnz")) {
            return 2;
        }
        // ARM32 conditional branches (beq, bne, blt, bge, bhi, bls, etc.)
        if (m.length() == 3 && m.startsWith("b") && !m.equals("bic") && !m.equals("bfi") && !m.equals("bfc")) {
            String cond = m.substring(1);
            if (cond.equals("eq") || cond.equals("ne") || cond.equals("cs") || cond.equals("hs")
                    || cond.equals("cc") || cond.equals("lo") || cond.equals("mi") || cond.equals("pl")
                    || cond.equals("vs") || cond.equals("vc") || cond.equals("hi") || cond.equals("ls")
                    || cond.equals("ge") || cond.equals("lt") || cond.equals("gt") || cond.equals("le")) {
                return 2;
            }
        }
        return 0;
    }

    private static long parseBranchTarget(Arm64Instruction inst) {
        if (inst == null || inst.fullAsm == null) return -1L;
        Matcher m = HEX_TARGET_PATTERN.matcher(inst.fullAsm);
        long last = -1L;
        while (m.find()) {
            try {
                last = Long.parseUnsignedLong(m.group(1), 16);
            } catch (NumberFormatException ignored) {
            }
        }
        return last;
    }

    private static String toGraphvizDot(Arm64Function fn, List<BasicBlock> blocks) {
        StringBuilder sb = new StringBuilder();
        sb.append("digraph \"").append(fn.getDisplayName().replace("\"", "\\\"")).append("\" {\n");
        sb.append("  node [shape=box, fontname=\"monospace\"];\n");
        for (BasicBlock b : blocks) {
            sb.append("  B").append(b.id).append(" [label=\"B").append(b.id)
                    .append(String.format(Locale.ROOT, " (0x%08X)\\l", b.startAddr));
            for (Arm64Instruction ins : b.instructions) {
                String line = ins.fullAsm != null ? ins.fullAsm : (ins.mnemonic != null ? ins.mnemonic : "");
                sb.append(line.replace("\\", "\\\\").replace("\"", "\\\"")).append("\\l");
            }
            sb.append("\"];\n");
        }
        for (BasicBlock b : blocks) {
            for (Edge e : b.edges) {
                String color = e.kind == Edge.KIND_TRUE ? "green"
                        : e.kind == Edge.KIND_FALSE ? "red" : "blue";
                sb.append("  B").append(e.from.id).append(" -> B").append(e.to.id)
                        .append(" [color=").append(color).append("];\n");
            }
        }
        sb.append("}\n");
        return sb.toString();
    }

    private static boolean isDarkTheme(Context ctx) {
        int night = ctx.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return night == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    private static String beginnerHint(Arm64Instruction inst) {
        if (inst == null || inst.mnemonic == null) return null;
        String m = inst.mnemonic.trim().toLowerCase(Locale.ROOT);
        if (m.equals("ret") || m.equals("retaa") || m.equals("retab")) return "Return to caller";
        if (m.equals("cbz")) return "Jump if register == 0";
        if (m.equals("cbnz")) return "Jump if register != 0";
        if (m.equals("tbz")) return "Jump if bit == 0";
        if (m.equals("tbnz")) return "Jump if bit != 0";
        if (m.equals("bl") || m.equals("blr") || m.equals("blx")) return "Call function";
        if (m.equals("b") || m.equals("bal")) return "Jump (always)";
        if (m.equals("b.eq") || m.equals("beq")) return "Jump if equal (==)";
        if (m.equals("b.ne") || m.equals("bne")) return "Jump if not equal (!=)";
        if (m.equals("b.lt") || m.equals("blt")) return "Jump if less (<)";
        if (m.equals("b.le") || m.equals("ble")) return "Jump if less or equal (<=)";
        if (m.equals("b.gt") || m.equals("bgt")) return "Jump if greater (>)";
        if (m.equals("b.ge") || m.equals("bge")) return "Jump if greater or equal (>=)";
        if (m.equals("b.hi") || m.equals("bhi")) return "Jump if unsigned >";
        if (m.equals("b.lo") || m.equals("blo")) return "Jump if unsigned <";
        if (m.equals("cmp") || m.equals("cmn")) return "Compare values (sets flags)";
        if (m.equals("nop")) return "Do nothing (padding / patched)";
        return null;
    }

    private interface OnBlockClickListener {
        void onBlockClick(BasicBlock block);
    }

    private interface OnScaleChangedListener {
        void onScaleChanged(float scale);
    }

    /** Custom vector Canvas renderer for layered basic-block flowcharts. */
    private static final class CfgCanvasView extends View {
        private final List<BasicBlock> blocks;
        private final boolean dark;
        private final float d;
        private float scale = 1.0f;
        private float contentW;
        private float contentH;
        private OnBlockClickListener listener;
        private OnScaleChangedListener scaleListener;
        private final ScaleGestureDetector scaleDetector;

        private final Paint cardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint headerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint codePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint branchCodePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Path path = new Path();
        private float downX, downY;

        CfgCanvasView(Context ctx, List<BasicBlock> blocks, boolean dark) {
            super(ctx);
            this.blocks = blocks;
            this.dark = dark;
            this.d = ctx.getResources().getDisplayMetrics().density;

            cardPaint.setColor(dark ? 0xFF1E293B : 0xFFFFFFFF);
            headerPaint.setColor(dark ? 0xFF0F172A : 0xFFE2E8F0);
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(1.5f * d);
            borderPaint.setColor(dark ? 0xFF475569 : 0xFF94A3B8);

            titlePaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            titlePaint.setTextSize(11f * d);
            titlePaint.setColor(dark ? 0xFF38BDF8 : 0xFF0369A1);

            codePaint.setTypeface(Typeface.MONOSPACE);
            codePaint.setTextSize(10f * d);
            codePaint.setColor(dark ? 0xFFE2E8F0 : 0xFF1E293B);

            branchCodePaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            branchCodePaint.setTextSize(10f * d);
            branchCodePaint.setColor(dark ? 0xFFFBBF24 : 0xFFB45309);

            edgePaint.setStyle(Paint.Style.STROKE);
            edgePaint.setStrokeWidth(2f * d);
            arrowPaint.setStyle(Paint.Style.FILL);

            scaleDetector = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override
                public boolean onScale(ScaleGestureDetector detector) {
                    setScale(scale * detector.getScaleFactor());
                    if (scaleListener != null) scaleListener.onScaleChanged(scale);
                    return true;
                }
            });

            layoutBlocks();
        }

        void setOnBlockClickListener(OnBlockClickListener l) {
            this.listener = l;
        }

        void setOnScaleChangedListener(OnScaleChangedListener l) {
            this.scaleListener = l;
        }

        void setScale(float next) {
            this.scale = Math.max(0.45f, Math.min(2.2f, next));
            requestLayout();
            invalidate();
        }

        private void layoutBlocks() {
            float cardW = 240f * d;
            float lineH = 14f * d;
            float headerH = 22f * d;
            float padX = 24f * d;
            float gapY = 34f * d;
            float gapX = 28f * d;

            // Simple readable BFS layering with max 2 blocks per row on phones
            for (BasicBlock b : blocks) {
                int shown = Math.min(b.instructions.size(), MAX_LINES_PER_CARD);
                int extra = b.instructions.size() > MAX_LINES_PER_CARD ? 1 : 0;
                b.w = cardW;
                b.h = headerH + (shown + extra) * lineH + 12f * d;
                b.layer = -1;
            }
            if (!blocks.isEmpty()) {
                List<BasicBlock> queue = new ArrayList<>();
                blocks.get(0).layer = 0;
                queue.add(blocks.get(0));
                int qi = 0;
                while (qi < queue.size()) {
                    BasicBlock cur = queue.get(qi++);
                    for (Edge e : cur.edges) {
                        if (e.to.layer == -1 && e.to.id > cur.id) {
                            e.to.layer = cur.layer + 1;
                            queue.add(e.to);
                        }
                    }
                }
            }
            for (int i = 0; i < blocks.size(); i++) {
                if (blocks.get(i).layer < 0) blocks.get(i).layer = i;
            }

            Map<Integer, List<BasicBlock>> rows = new LinkedHashMap<>();
            for (BasicBlock b : blocks) {
                rows.computeIfAbsent(b.layer, k -> new ArrayList<>()).add(b);
            }

            float maxRowW = cardW + padX * 2;
            for (List<BasicBlock> row : rows.values()) {
                float rw = row.size() * cardW + Math.max(0, row.size() - 1) * gapX + padX * 2;
                if (rw > maxRowW) maxRowW = rw;
            }

            float curY = 18f * d;
            for (List<BasicBlock> row : rows.values()) {
                float rw = row.size() * cardW + Math.max(0, row.size() - 1) * gapX;
                float startX = (maxRowW - rw) / 2f;
                float maxH = 0;
                for (int i = 0; i < row.size(); i++) {
                    BasicBlock b = row.get(i);
                    b.x = startX + i * (cardW + gapX);
                    b.y = curY;
                    if (b.h > maxH) maxH = b.h;
                }
                curY += maxH + gapY;
            }
            contentW = maxRowW + 40f * d; // margin for loopback edges
            contentH = curY + 20f * d;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension(
                    Math.max(1, Math.round(contentW * scale)),
                    Math.max(1, Math.round(contentH * scale)));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.save();
            canvas.scale(scale, scale);

            // 1. Draw edges behind block cards
            for (BasicBlock b : blocks) {
                for (int ei = 0; ei < b.edges.size(); ei++) {
                    Edge e = b.edges.get(ei);
                    int color = e.kind == Edge.KIND_TRUE ? (dark ? 0xFF22C55E : 0xFF15803D)
                            : e.kind == Edge.KIND_FALSE ? (dark ? 0xFFEF4444 : 0xFFB91C1C)
                            : (dark ? 0xFF60A5FA : 0xFF1D4ED8);
                    edgePaint.setColor(color);
                    arrowPaint.setColor(color);

                    float xOff = (b.edges.size() > 1) ? (e.kind == Edge.KIND_TRUE ? -24f * d : 24f * d) : 0f;
                    float sx = e.from.x + e.from.w / 2f + xOff;
                    float sy = e.from.y + e.from.h;
                    float tx = e.to.x + e.to.w / 2f;
                    float ty = e.to.y;

                    path.reset();
                    if (e.to.y <= e.from.y) {
                        // Back-edge (loop): route cleanly along the right side
                        float rx = Math.max(e.from.x + e.from.w, e.to.x + e.to.w) + 22f * d;
                        path.moveTo(e.from.x + e.from.w, e.from.y + e.from.h / 2f);
                        path.cubicTo(rx, e.from.y + e.from.h / 2f, rx, ty + 14f * d, e.to.x + e.to.w, ty + 14f * d);
                        canvas.drawPath(path, edgePaint);
                        drawArrowHead(canvas, e.to.x + e.to.w, ty + 14f * d, -1, 0);
                    } else {
                        float midY = (sy + ty) / 2f;
                        path.moveTo(sx, sy);
                        path.cubicTo(sx, midY, tx, midY, tx, ty - 2f * d);
                        canvas.drawPath(path, edgePaint);
                        drawArrowHead(canvas, tx, ty, 0, 1);
                    }
                }
            }

            // 2. Draw block cards
            float radius = 8f * d;
            float lineH = 14f * d;
            float headerH = 22f * d;
            for (BasicBlock b : blocks) {
                rect.set(b.x, b.y, b.x + b.w, b.y + b.h);
                canvas.drawRoundRect(rect, radius, radius, cardPaint);

                rect.set(b.x, b.y, b.x + b.w, b.y + headerH);
                canvas.drawRoundRect(rect, radius, radius, headerPaint);

                borderPaint.setColor(b.isEntry ? 0xFF22C55E
                        : b.isExit ? 0xFFEF4444
                        : (dark ? 0xFF475569 : 0xFF94A3B8));
                rect.set(b.x, b.y, b.x + b.w, b.y + b.h);
                canvas.drawRoundRect(rect, radius, radius, borderPaint);

                String badge = b.isEntry ? " · ENTRY" : (b.isExit ? " · EXIT" : "");
                titlePaint.setColor(b.isEntry ? (dark ? 0xFF4ADE80 : 0xFF15803D)
                        : b.isExit ? (dark ? 0xFFF87171 : 0xFFB91C1C)
                        : (dark ? 0xFF38BDF8 : 0xFF0369A1));
                canvas.drawText(String.format(Locale.ROOT, "B%d%s  0x%X", b.id, badge, b.startAddr),
                        b.x + 8f * d, b.y + 15f * d, titlePaint);

                int count = b.instructions.size();
                int shown = Math.min(count, MAX_LINES_PER_CARD);
                float ty = b.y + headerH + 12f * d;
                for (int i = 0; i < shown; i++) {
                    Arm64Instruction ins = b.instructions.get(i);
                    String txt = ins.fullAsm != null ? ins.fullAsm : (ins.mnemonic != null ? ins.mnemonic : "");
                    if (txt.length() > 32) txt = txt.substring(0, 31) + "…";
                    Paint p = (i == count - 1 && classifyControl(ins) != 0) ? branchCodePaint : codePaint;
                    canvas.drawText(txt, b.x + 8f * d, ty, p);
                    ty += lineH;
                }
                if (count > MAX_LINES_PER_CARD) {
                    canvas.drawText("… +" + (count - MAX_LINES_PER_CARD) + " more (tap)",
                            b.x + 8f * d, ty, titlePaint);
                }
            }
            canvas.restore();
        }

        private void drawArrowHead(Canvas c, float x, float y, float dx, float dy) {
            float sz = 6f * d;
            path.reset();
            path.moveTo(x, y);
            if (dx != 0) {
                path.lineTo(x - dx * sz, y - sz * 0.7f);
                path.lineTo(x - dx * sz, y + sz * 0.7f);
            } else {
                path.lineTo(x - sz * 0.7f, y - dy * sz);
                path.lineTo(x + sz * 0.7f, y - dy * sz);
            }
            path.close();
            c.drawPath(path, arrowPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            scaleDetector.onTouchEvent(event);
            if (scaleDetector.isInProgress()) {
                return true;
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    downX = event.getX();
                    downY = event.getY();
                    return true;
                }
                case MotionEvent.ACTION_UP -> {
                    if (Math.hypot(event.getX() - downX, event.getY() - downY) < 12f * d && listener != null) {
                        float cx = event.getX() / scale;
                        float cy = event.getY() / scale;
                        for (BasicBlock b : blocks) {
                            if (cx >= b.x && cx <= b.x + b.w && cy >= b.y && cy <= b.y + b.h) {
                                listener.onBlockClick(b);
                                performClick();
                                return true;
                            }
                        }
                    }
                    return true;
                }
            }
            return super.onTouchEvent(event);
        }

        @Override
        public boolean performClick() {
            return super.performClick();
        }
    }
}
