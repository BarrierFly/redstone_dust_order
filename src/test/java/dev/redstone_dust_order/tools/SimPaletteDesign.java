/*
 * This file is part of the Redstone Dust Update Order project.
 *
 * Released into the public domain under the Unlicense.
 * <https://unlicense.org/>
 *
 * This software is free software: you can redistribute it and/or modify it
 * under the terms of the Unlicense. You may copy, modify, publish,
 * perform, sublicense and/or distribute it, in source code form or as a
 * compiled binary, for any purpose, with or without fee.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND.
 */

package dev.redstone_dust_order.tools;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;

import javax.imageio.ImageIO;

import dev.redstone_dust_order.order.FourierPalette;
import dev.redstone_dust_order.order.OrderTable;
import dev.redstone_dust_order.order.RedstoneHash;

/**
 * Offline derivation of the simulator-readable default palette.
 *
 * <p>The problem: the simulator's Fourier embedding gives all 60 orders a colour,
 * but the cloud is crowded — the worst pair is only ~9 apart in RGB, and two of
 * the six <em>main</em> orders are ~31 apart. We want to keep each order
 * recognisably in its Fourier colour family while pulling the whole set apart.
 *
 * <p>Method (anchored max-min dispersion, perceptual):
 * <ol>
 *   <li>anchors = the simulator's Fourier colours, converted to OKLab;</li>
 *   <li>each order's colour may move inside an OKLab ball of radius {@code R}
 *       around its anchor (the "still looks like the simulator" constraint) and
 *       must stay inside the sRGB gamut. Optionally ({@code hue} argument) the
 *       move is further restricted to a hue tolerance about the anchor's hue,
 *       so separation comes from lightness/chroma and the colour family is
 *       preserved;</li>
 *   <li>maximise the smallest pairwise OKLab distance, evaluated under every
 *       uniform gain vanilla applies to the neutral dust texture
 *       (grey 254/235/217 -> gains 0.996/0.920/0.851), i.e. under the worst
 *       shading the eye will actually see;</li>
 *   <li>solve by alternating projection: for a candidate separation {@code D},
 *       repeatedly push every pair closer than {@code D} apart, then project each
 *       colour back into its anchor ball and the gamut; binary-search the largest
 *       {@code D} that converges.</li>
 * </ol>
 *
 * <p>The shipped palette bakes the resulting 60 sRGB integers as constants (see
 * {@code SimReadablePalette}); this tool is the reproducible derivation and the
 * source of the numbers the unit tests pin. It lives in the test source set on
 * purpose, like {@link TablePngDump}: it answers "is this palette readable and
 * still simulator-like", which does not belong in the jar.
 *
 * <pre>
 * java -cp &lt;test-classpath&gt; dev.redstone_dust_order.tools.SimPaletteDesign \
 *      &lt;radius&gt; &lt;outPrefix&gt; [hue [toleranceDeg]]
 * </pre>
 *
 * Prints metrics and a bake-ready {@code int[]} to stdout; writes
 * {@code <outPrefix>-swatches.png} (anchor row vs derived row, plus a shaded
 * copy) and {@code <outPrefix>-table.png} (the (mode,A,B) world pattern).
 */
public final class SimPaletteDesign
{
	/** Uniform gains vanilla applies to the neutral dust texture. */
	private static final double[] GAINS = {1.000, 0.996, 0.920, 0.851};

	/**
	 * Hue tolerance in radians, or -1 for the free OKLab ball. When &gt;= 0 every
	 * colour stays within this angle of its anchor's OKLCH hue and moves in
	 * lightness/chroma inside radius R. Hue is the cue that makes a colour read
	 * as "the same family" as the simulator's, so bounding it preserves
	 * recognisable similarity while lightness/chroma do the separating.
	 *
	 * <p>Exact hue locking (tol 0) is infeasible: some Fourier pairs differ only
	 * in hue, so they could never be pulled apart. A small tolerance is what
	 * makes the constraint satisfiable.
	 */
	private static double hueTol = -1;

	/**
	 * Max chroma movement about the anchor (both directions), or -1 for uncapped.
	 * Capping chroma keeps the simulator's muted saturation character — the thing
	 * that makes it look like the simulator rather than a neon remix — and forces
	 * the separation to come from lightness, which reads well on shaded dust.
	 */
	private static double chromaCap = -1;

	private static final int SWATCH = 16;
	private static final int COLS = 10;

	private SimPaletteDesign() {}

	public static void main(String[] args) throws IOException
	{
		double radius = args.length > 0 ? Double.parseDouble(args[0]) : 0.10;
		String prefix = args.length > 1 ? args[1] : "sim-readable";
		if (args.length > 2 && args[2].equalsIgnoreCase("hue")) {
			double deg = args.length > 3 ? Double.parseDouble(args[3]) : 15;
			hueTol = Math.toRadians(deg);
			if (args.length > 4) chromaCap = Double.parseDouble(args[4]);
		}

		OrderTable table = OrderTable.get();
		int n = table.orderCount();
		FourierPalette fourier = new FourierPalette();

		double[][] anchor = new double[n][];   // OKLab
		int[] anchorRgb = new int[n];
		for (int i = 0; i < n; i++) {
			anchorRgb[i] = fourier.color(i) & 0xFFFFFF;
			anchor[i] = oklab(anchorRgb[i]);
		}

		double[][] p = solve(anchor, radius);

		int[] derived = new int[n];
		for (int i = 0; i < n; i++) derived[i] = pack(p[i]);

		report(anchor, anchorRgb, derived, radius);
		emitConstants(derived);

		writeSwatches(prefix + "-swatches.png", anchorRgb, derived);
		writeTable(prefix + "-table.png", derived);
	}

	// ---------------------------------------------------------------- solver

	/**
	 * Largest separation D (worst-gain OKLab) achievable while every colour stays
	 * within {@code radius} of its anchor and inside the gamut. Returns sRGB
	 * floats in [0,255].
	 */
	private static double[][] solve(double[][] anchor, double radius)
	{
		int n = anchor.length;
		double[][] start = new double[n][];
		for (int i = 0; i < n; i++) start[i] = srgb(anchor[i]);

		double lo = minSeparation(start);
		double hi = lo + 2 * radius + 0.05;   // no pair can beat anchor-gap + 2R

		double[][] best = start;
		for (int iter = 0; iter < 20; iter++) {
			double mid = (lo + hi) / 2;
			double[][] cand = relax(start, anchor, radius, mid);
			double got = minSeparation(cand);
			// Alternating projection plateaus a little below the requested target,
			// so accept on real improvement rather than exact feasibility.
			if (got > lo + 1e-5) {
				lo = got;
				best = cand;
			} else {
				hi = mid;
			}
		}
		// One final relax at the achieved target to squeeze out rounding slack.
		return relax(best, anchor, radius, lo);
	}

	/** Alternating projection: separate close pairs, then re-anchor + re-gamut. */
	private static double[][] relax(double[][] from, double[][] anchor, double radius, double target)
	{
		int n = from.length;
		double[][] p = new double[n][];
		for (int i = 0; i < n; i++) p[i] = from[i].clone();

		for (int sweep = 0; sweep < 60; sweep++) {
			boolean moved = false;

			// Cache the pair distances once per sweep (the comparator must not
			// recompute them), then visit worst pairs first, tie-break by index.
			double[][] d = new double[n][n];
			for (int i = 0; i < n; i++)
				for (int j = i + 1; j < n; j++)
					d[i][j] = d[j][i] = minSeparationPair(p[i], p[j]);
			Integer[] order = pairOrder(d, n);

			for (int idx : order) {
				int i = idx / n, j = idx % n;
				if (d[i][j] >= target) continue;
				double g = worstGain(p[i], p[j]);
				double[] ci = oklab(scale(p[i], g));
				double[] cj = oklab(scale(p[j], g));
				double dd = dist(ci, cj);
				if (dd >= target) continue;

				double need = (target - dd) / 2 * 0.9;   // damped to avoid cycling
				double[] u = unit(sub(cj, ci));
				double[] ni = sub(ci, mul(u, need));
				double[] nj = add(cj, mul(u, need));

				p[i] = project(anchor[i], radius, unscale(srgb(ni), g));
				p[j] = project(anchor[j], radius, unscale(srgb(nj), g));
				moved = true;
			}
			if (!moved) break;
		}
		return p;
	}

	/** Clamp to gamut, then clamp to the anchor ball (hue-locked: lightness/chroma disc). */
	private static double[] project(double[] anchor, double radius, double[] rgb)
	{
		double[] c = new double[3];
		for (int k = 0; k < 3; k++) c[k] = clamp(rgb[k], 0, 255);
		double[] lab = oklab(pack(c));

		if (hueTol >= 0) {
			double aH = Math.atan2(anchor[2], anchor[1]);
			double aL = anchor[0], aC = Math.hypot(anchor[1], anchor[2]);
			double L = lab[0], C = Math.hypot(lab[1], lab[2]);
			double h = Math.atan2(lab[2], lab[1]);
			double dh = wrapPi(h - aH);
			if (Math.abs(dh) > hueTol) h = aH + Math.signum(dh) * hueTol;
			double d = Math.hypot(L - aL, C - aC);
			if (d > radius) {
				double t = radius / d;
				L = aL + (L - aL) * t;
				C = aC + (C - aC) * t;
			}
			double cHi = chromaMax(L, h);
			if (chromaCap >= 0) cHi = Math.min(cHi, aC + chromaCap);
			double cLo = chromaCap >= 0 ? Math.max(0, aC - chromaCap) : 0;
			C = clamp(C, cLo, cHi);
			lab = new double[] {L, C * Math.cos(h), C * Math.sin(h)};
			c = srgb(lab);
			for (int k = 0; k < 3; k++) c[k] = clamp(c[k], 0, 255);
			return c;
		}

		double d = dist(lab, anchor);
		if (d > radius) {
			double t = radius / d;
			lab = add(anchor, mul(sub(lab, anchor), t));
			c = srgb(lab);
			for (int k = 0; k < 3; k++) c[k] = clamp(c[k], 0, 255);
		}
		return c;
	}

	/** Largest chroma at (L, hue) that stays inside the sRGB gamut. */
	private static double chromaMax(double L, double h)
	{
		double lo = 0, hi = 0.5;
		for (int i = 0; i < 24; i++) {
			double mid = (lo + hi) / 2;
			if (inGamut(L, mid, h)) lo = mid; else hi = mid;
		}
		return lo;
	}

	private static boolean inGamut(double L, double C, double h)
	{
		double[] c = srgb(new double[] {L, C * Math.cos(h), C * Math.sin(h)});
		return c[0] >= -0.5 && c[0] <= 255.5 && c[1] >= -0.5 && c[1] <= 255.5 && c[2] >= -0.5 && c[2] <= 255.5;
	}

	private static Integer[] pairOrder(double[][] d, int n)
	{
		Integer[] idx = new Integer[n * (n - 1) / 2];
		int k = 0;
		for (int i = 0; i < n; i++) for (int j = i + 1; j < n; j++) idx[k++] = i * n + j;
		java.util.Arrays.sort(idx, (a, b) -> {
			int c = Double.compare(d[a / n][a % n], d[b / n][b % n]);
			return c != 0 ? c : Integer.compare(a, b);
		});
		return idx;
	}

	// --------------------------------------------------------------- metrics

	private static double worstGain(double[] a, double[] b)
	{
		double best = GAINS[0], bd = Double.MAX_VALUE;
		for (double g : GAINS) {
			double d = dist(oklab(scale(a, g)), oklab(scale(b, g)));
			if (d < bd) { bd = d; best = g; }
		}
		return best;
	}

	private static double minSeparationPair(double[] a, double[] b)
	{
		double worst = Double.MAX_VALUE;
		for (double g : GAINS) worst = Math.min(worst, dist(oklab(scale(a, g)), oklab(scale(b, g))));
		return worst;
	}

	private static double minSeparation(double[][] p)
	{
		double worst = Double.MAX_VALUE;
		for (int i = 0; i < p.length; i++)
			for (int j = i + 1; j < p.length; j++)
				worst = Math.min(worst, minSeparationPair(p[i], p[j]));
		return worst;
	}

	private static void report(double[][] anchor, int[] anchorRgb, int[] derived, double radius)
	{
		int n = derived.length;
		double minLab = Double.MAX_VALUE, maxDev = 0;
		double minRgb = Double.MAX_VALUE;
		double mainLab = Double.MAX_VALUE, mainRgb = Double.MAX_VALUE;

		for (int i = 0; i < n; i++) {
			maxDev = Math.max(maxDev, dist(oklab(derived[i]), anchor[i]));
			for (int j = i + 1; j < n; j++) {
				double dl = minSeparationPair(srgbF(derived[i]), srgbF(derived[j]));
				double dr = rgbGainSeparation(derived[i], derived[j]);
				minLab = Math.min(minLab, dl);
				minRgb = Math.min(minRgb, dr);
				if (i < 6 && j < 6) { mainLab = Math.min(mainLab, dl); mainRgb = Math.min(mainRgb, dr); }
			}
		}

		System.out.println("radius R            = " + radius
				+ (hueTol >= 0 ? String.format("   hue tol %.0f deg", Math.toDegrees(hueTol)) : "   (free OKLab ball)")
				+ (chromaCap >= 0 ? String.format("   chroma cap %.2f", chromaCap) : ""));
		System.out.println("min pairwise OKLab  = " + fmt(minLab) + "   (worst gain)");
		System.out.println("min pairwise RGB    = " + fmt(minRgb) + "   (worst gain; Fourier ~7.7)");
		System.out.println("main-6 min OKLab    = " + fmt(mainLab));
		System.out.println("main-6 min RGB      = " + fmt(mainRgb) + "   (Fourier ~26.4, high-contrast 112.8)");
		System.out.println("max anchor deviation= " + fmt(maxDev) + "   (<= R by construction)");

		int wi = 0, wj = 1;
		double wd = Double.MAX_VALUE;
		for (int i = 0; i < n; i++) for (int j = i + 1; j < n; j++) {
			double d = minSeparationPair(srgbF(derived[i]), srgbF(derived[j]));
			if (d < wd) { wd = d; wi = i; wj = j; }
		}
		System.out.println("worst pair = " + wi + "," + wj
				+ "  #" + Integer.toHexString(derived[wi]) + " / #" + Integer.toHexString(derived[wj])
				+ "  anchors #" + Integer.toHexString(anchorRgb[wi]) + " / #" + Integer.toHexString(anchorRgb[wj]));
		System.out.println();
		System.out.println("rank  anchor    derived   dE(anchor)");
		for (int i = 0; i < n; i++) {
			System.out.println(String.format("%4d  #%06X  #%06X  %.4f",
					i, anchorRgb[i], derived[i], dist(oklab(derived[i]), anchor[i])));
		}
		System.out.println();
	}

	private static double rgbGainSeparation(int a, int b)
	{
		double worst = Double.MAX_VALUE;
		for (double g : GAINS) {
			double dr = (((a >> 16) & 0xFF) - ((b >> 16) & 0xFF)) * g;
			double dg = (((a >> 8) & 0xFF) - ((b >> 8) & 0xFF)) * g;
			double db = ((a & 0xFF) - (b & 0xFF)) * g;
			worst = Math.min(worst, Math.sqrt(dr * dr + dg * dg + db * db));
		}
		return worst;
	}

	private static void emitConstants(int[] derived)
	{
		System.out.println("public static final int[] COLORS = {");
		for (int i = 0; i < derived.length; i++) {
			if (i % 6 == 0) System.out.print("\t\t");
			System.out.print(String.format("0x%06X,", derived[i]));
			System.out.print(i % 6 == 5 ? "\n" : " ");
		}
		System.out.println("};");
	}

	// ------------------------------------------------------------------ png

	private static void writeSwatches(String path, int[] anchor, int[] derived) throws IOException
	{
		int rows = (anchor.length + COLS - 1) / COLS;
		int gridW = COLS * SWATCH, gridH = rows * SWATCH;
		int gap = 8;
		int w = gridW * 2 + gap * 3;
		int h = gridH * 2 + gap * 3;

		BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
		java.awt.Graphics2D g = img.createGraphics();
		g.setColor(java.awt.Color.BLACK);
		g.fillRect(0, 0, w, h);

		// top: anchors (gain 1) | derived (gain 1); bottom: same at gain 0.851.
		drawGrid(img, anchor, gap, gap, 1.0);
		drawGrid(img, derived, gap * 2 + gridW, gap, 1.0);
		drawGrid(img, anchor, gap, gap * 2 + gridH, 0.851);
		drawGrid(img, derived, gap * 2 + gridW, gap * 2 + gridH, 0.851);
		g.dispose();
		ImageIO.write(img, "png", new File(path));
		System.out.println("wrote " + path);
	}

	private static void drawGrid(BufferedImage img, int[] colors, int ox, int oy, double gain)
	{
		for (int i = 0; i < colors.length; i++) {
			int x = ox + (i % COLS) * SWATCH, y = oy + (i / COLS) * SWATCH;
			int rgb = gain(colors[i], gain);
			for (int dy = 0; dy < SWATCH; dy++)
				for (int dx = 0; dx < SWATCH; dx++)
					img.setRGB(x + dx, y + dy, rgb);
		}
	}

	private static void writeTable(String path, int[] derived) throws IOException
	{
		final int tile = 16, margin = 4;
		OrderTable table = OrderTable.get();
		int w = margin + RedstoneHash.MODE_COUNT * (tile + margin);
		int h = margin + tile + margin;
		BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
		for (int mode = 0; mode < RedstoneHash.MODE_COUNT; mode++) {
			int ox = margin + mode * (tile + margin);
			for (int a = 0; a < tile; a++) {
				for (int b = 0; b < tile; b++) {
					int index = table.orderIndex(mode, a, b);
					int rgb = index < 0 ? 0x101010 : derived[index];
					img.setRGB(ox + b, margin + a, rgb);
				}
			}
		}
		ImageIO.write(img, "png", new File(path));
		System.out.println("wrote " + path);
	}

	private static int gain(int rgb, double g)
	{
		int r = (int) Math.round(((rgb >> 16) & 0xFF) * g);
		int gg = (int) Math.round(((rgb >> 8) & 0xFF) * g);
		int b = (int) Math.round((rgb & 0xFF) * g);
		return (r << 16) | (gg << 8) | b;
	}

	// ------------------------------------------------------------- oklab/srgb

	private static double[] srgbF(int rgb)
	{
		return new double[] {(rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF};
	}

	private static double[] scale(double[] c, double g)
	{
		return new double[] {c[0] * g, c[1] * g, c[2] * g};
	}

	private static double[] unscale(double[] c, double g)
	{
		return new double[] {c[0] / g, c[1] / g, c[2] / g};
	}

	private static int pack(double[] c)
	{
		int r = (int) Math.round(clamp(c[0], 0, 255));
		int g = (int) Math.round(clamp(c[1], 0, 255));
		int b = (int) Math.round(clamp(c[2], 0, 255));
		return (r << 16) | (g << 8) | b;
	}

	/** sRGB bytes [0,255] -> OKLab. */
	private static double[] oklab(int rgb)
	{
		return oklab(new double[] {(rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF});
	}

	/**
	 * Public OKLab accessor so the verification tests reuse this one perceptual
	 * implementation instead of duplicating the colour math.
	 */
	public static double[] labOf(int rgb)
	{
		return oklab(rgb);
	}

	private static double[] oklab(double[] c)
	{
		double r = lin(c[0] / 255), g = lin(c[1] / 255), b = lin(c[2] / 255);
		double l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
		double m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
		double s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
		return new double[] {
			0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
			1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
			0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
		};
	}

	/** OKLab -> sRGB bytes [0,255] (may leave gamut; caller clamps). */
	private static double[] srgb(double[] lab)
	{
		double L = lab[0], a = lab[1], b = lab[2];
		double l = L + 0.3963377774 * a + 0.2158037573 * b;
		double m = L - 0.1055613458 * a - 0.0638541728 * b;
		double s = L - 0.0894841775 * a - 1.2914855480 * b;
		l = l * l * l; m = m * m * m; s = s * s * s;
		double r = +4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s;
		double g = -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s;
		double bb = -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s;
		return new double[] {srgbByte(r), srgbByte(g), srgbByte(bb)};
	}

	private static double lin(double c)
	{
		return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
	}

	private static double srgbByte(double c)
	{
		double v = c <= 0.0031308 ? 12.92 * c : 1.055 * Math.pow(c, 1 / 2.4) - 0.055;
		return v * 255;
	}

	private static double[] sub(double[] a, double[] b)
	{
		return new double[] {a[0] - b[0], a[1] - b[1], a[2] - b[2]};
	}

	private static double[] add(double[] a, double[] b)
	{
		return new double[] {a[0] + b[0], a[1] + b[1], a[2] + b[2]};
	}

	private static double[] mul(double[] a, double t)
	{
		return new double[] {a[0] * t, a[1] * t, a[2] * t};
	}

	private static double dist(double[] a, double[] b)
	{
		double d0 = a[0] - b[0], d1 = a[1] - b[1], d2 = a[2] - b[2];
		return Math.sqrt(d0 * d0 + d1 * d1 + d2 * d2);
	}

	private static double[] unit(double[] a)
	{
		double d = Math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]);
		if (d < 1e-12) return new double[] {0, 0, 0};
		return mul(a, 1 / d);
	}

	private static double clamp(double v, double lo, double hi)
	{
		return Math.max(lo, Math.min(hi, v));
	}

	private static double wrapPi(double a)
	{
		while (a > Math.PI) a -= 2 * Math.PI;
		while (a < -Math.PI) a += 2 * Math.PI;
		return a;
	}

	private static String fmt(double v)
	{
		return String.format("%.4f", v);
	}
}