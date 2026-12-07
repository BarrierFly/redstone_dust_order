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

package dev.redstone_dust_order.order;

/**
 * Default palette: the browser simulator's Fourier colours, respaced so they can
 * actually be told apart on a dust line while still reading as the simulator.
 *
 * <h2>How it was derived</h2>
 *
 * The simulator's {@link FourierPalette} gives all 60 orders a colour, but the
 * cloud is crowded: the worst pair is ~9 apart in RGB and two of the six
 * <em>main</em> orders only ~31. This palette keeps every order in its Fourier
 * colour family and pulls the set apart. It is the output of an anchored
 * max-min dispersion in perceptual OKLab space, reproducible with the test-scope
 * tool {@code dev.redstone_dust_order.tools.SimPaletteDesign}:
 *
 * <pre>
 * java -cp &lt;test-classpath&gt; dev.redstone_dust_order.tools.SimPaletteDesign 0.22 out hue 20 0.05
 * </pre>
 *
 * Each colour starts at its Fourier anchor and may move only within:
 * <ul>
 *   <li>hue: &plusmn;20&deg; of the anchor's OKLCH hue — the cue that keeps it
 *       recognisably "the same colour" as the simulator's;</li>
 *   <li>chroma: &plusmn;0.05 of the anchor's — keeps the simulator's muted
 *       saturation character instead of turning it into a neon remix;</li>
 *   <li>lightness/chroma: an OKLab disc of radius 0.22 about the anchor — the
 *       freedom that actually creates separation, spent mostly on lightness so
 *       the palette gains a readable value scale;</li>
 *   <li>the sRGB gamut.</li>
 * </ul>
 * Within those bounds the smallest pairwise OKLab distance is maximised under
 * every uniform gain vanilla applies to the neutral dust texture (grey
 * 254/235/217 &rarr; gains 0.996/0.920/0.851), i.e. under the worst shading the
 * eye will see.
 *
 * <h2>Measured result (post-rounding, worst gain)</h2>
 *
 * <ul>
 *   <li>all 60 pairs: min RGB distance 27.4 (Fourier: 7.7);</li>
 *   <li>six main pairs: min RGB distance 63.0 (Fourier: 26.4);</li>
 *   <li>the two 24.27% orders land ~77 apart, the strongest main pair;</li>
 *   <li>every colour stays within hue 20&deg;, chroma 0.05 and OKLab 0.22 of its
 *       Fourier anchor.</li>
 * </ul>
 *
 * <p>The 60 integers below are baked so the render path and every JVM see
 * bit-identical colours; the tool above is the derivation and the source of the
 * numbers {@code SimReadablePaletteTest} pins. Unlike {@link HighContrastPalette}
 * this keeps all 60 orders distinct (the simulator's structure) rather than
 * collapsing the rare ~3% into one family.
 */
public final class SimReadablePalette implements Palette
{
	/**
	 * Colours for order indices 0..59 in the table's frequency order, derived as
	 * described above. Indices 0..5 are the six main orders (24.27%, 24.27%,
	 * then 12.13% four times).
	 */
	public static final int[] COLORS = {
			0xAE8800, 0x9B2F00, 0x01B731, 0x336200, 0x2F9F79, 0x535341,
			0xDEC893, 0x2E677D, 0x766B65, 0x302D28, 0xC5D923, 0x848C80,
			0x775C00, 0xFC9936, 0x7A2377, 0xA14D5D, 0x72D000, 0x019523,
			0x3C54AA, 0x7A77A8, 0xAB5A0E, 0xFFA098, 0x753C4D, 0xC45F9F,
			0x83AC4E, 0x85B19F, 0x007B59, 0x364200, 0xC4996F, 0xD34543,
			0x00C9DA, 0xA8F4BF, 0xD785A0, 0xA00B49, 0xDEE1E1, 0x99D3C9,
			0x97CD7C, 0x708133, 0x488BE2, 0xA38ECE, 0xC7B0BB, 0xB4726D,
			0x004A4A, 0x492E57, 0xFFC11F, 0xFD735D, 0x02F2F0, 0x8EFD78,
			0xF06FC8, 0xB92A82, 0xC9AC00, 0x248899, 0x6A3500, 0xD96D0C,
			0x79518B, 0x571100, 0x00ECA4, 0x00C592, 0x5526BD, 0x540784,
	};

	/** Uniform gains vanilla applies to the neutral dust texture. */
	private static final double[] GAINS = {1.000, 0.996, 0.920, 0.851};

	private final int[] colors;

	public SimReadablePalette()
	{
		OrderTable table = OrderTable.get();
		int count = table.orderCount();
		this.colors = new int[count];

		for (int i = 0; i < count; i++) {
			this.colors[i] = HighContrastPalette.opaque(COLORS[i]);
		}
	}

	@Override
	public int color(int orderIndex)
	{
		return this.colors[orderIndex];
	}

	@Override
	public String translationKey()
	{
		return "redstone_dust_order.palette.sim_readable";
	}

	/**
	 * Smallest pairwise RGB distance over all 60 colours, minimised across every
	 * uniform gain vanilla applies to the dust texture. The number that shows
	 * this palette fixes the Fourier cloud's collisions.
	 */
	public static double worstCaseSeparation()
	{
		return separation(COLORS.length);
	}

	/**
	 * Smallest pairwise RGB distance over the six main colours, minimised across
	 * the same gains. The number that matters for the ~97% of blocks you see.
	 */
	public static double mainWorstCaseSeparation()
	{
		return separation(6);
	}

	private static double separation(int count)
	{
		double worst = Double.MAX_VALUE;

		for (int i = 0; i < count; i++) {
			for (int j = i + 1; j < count; j++) {
				for (double gain : GAINS) {
					double dr = (((COLORS[i] >> 16) & 0xFF) - ((COLORS[j] >> 16) & 0xFF)) * gain;
					double dg = (((COLORS[i] >> 8) & 0xFF) - ((COLORS[j] >> 8) & 0xFF)) * gain;
					double db = ((COLORS[i] & 0xFF) - (COLORS[j] & 0xFF)) * gain;
					worst = Math.min(worst, Math.sqrt(dr * dr + dg * dg + db * db));
				}
			}
		}

		return worst;
	}
}