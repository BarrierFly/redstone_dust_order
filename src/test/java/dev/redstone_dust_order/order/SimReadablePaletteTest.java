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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import dev.redstone_dust_order.client.Config;
import dev.redstone_dust_order.tools.SimPaletteDesign;

/**
 * Pins the simulator-readable default palette on both halves of its contract:
 * it must actually separate the orders (the reason it exists) AND stay inside
 * the perceptual neighbourhood of the simulator's Fourier colours (the reason
 * it is recognisable). The bounds below are the derivation parameters plus a
 * little slack for sRGB rounding; see {@link SimReadablePalette} and
 * {@link SimPaletteDesign}.
 */
class SimReadablePaletteTest
{
	// Derivation parameters (SimPaletteDesign 0.22 ... hue 20 0.05) + rounding slack.
	private static final double MAX_OKLAB_DEVIATION = 0.23;
	private static final double MAX_HUE_DEVIATION_RAD = Math.toRadians(21);
	private static final double MAX_CHROMA_DEVIATION = 0.055;
	// Below this chroma a colour is effectively grey and its hue is meaningless.
	private static final double GREY_CHROMA = 0.02;

	private static double chroma(double[] lab)
	{
		return Math.hypot(lab[1], lab[2]);
	}

	private static double hue(double[] lab)
	{
		return Math.atan2(lab[2], lab[1]);
	}

	private static double wrapPi(double a)
	{
		while (a > Math.PI) a -= 2 * Math.PI;
		while (a < -Math.PI) a += 2 * Math.PI;
		return a;
	}

	@Test
	@DisplayName("the simulator-readable palette is opaque and gives all 60 orders their own colour")
	void opaqueAndInjective()
	{
		OrderTable table = OrderTable.get();
		SimReadablePalette palette = new SimReadablePalette();
		assertEquals(table.orderCount(), SimReadablePalette.COLORS.length);

		Set<Integer> seen = new HashSet<Integer>();
		for (int i = 0; i < table.orderCount(); i++) {
			assertEquals(0xFF000000, palette.color(i) & 0xFF000000, "order " + i + " is not opaque");
			assertTrue(seen.add(Integer.valueOf(palette.color(i))), "two orders share a colour: " + i);
		}
		assertEquals(60, seen.size());
	}

	@Test
	@DisplayName("the simulator-readable palette pulls the whole Fourier cloud apart")
	void separatesAllOrders()
	{
		// Fourier bottoms out ~7.7 under the worst texture gain; this must be a
		// clear multiple of that, measured the same way.
		assertTrue(SimReadablePalette.worstCaseSeparation() > 25.0,
				"rare orders drifted together: " + SimReadablePalette.worstCaseSeparation());
		assertTrue(SimReadablePalette.worstCaseSeparation() > 2 * FourierPalette.worstCaseSeparation(),
				"not a clear improvement over the simulator");
	}

	@Test
	@DisplayName("the simulator-readable palette separates the six main orders")
	void separatesMainOrders()
	{
		// The ~97% of blocks you actually look at. Fourier manages ~26.4 here.
		assertTrue(SimReadablePalette.mainWorstCaseSeparation() > 50.0,
				"main colours drifted together: " + SimReadablePalette.mainWorstCaseSeparation());
	}

	@Test
	@DisplayName("every colour stays in its simulator colour family")
	void staysNearSimulator()
	{
		FourierPalette fourier = new FourierPalette();
		SimReadablePalette palette = new SimReadablePalette();

		for (int i = 0; i < SimReadablePalette.COLORS.length; i++) {
			double[] a = SimPaletteDesign.labOf(fourier.color(i) & 0xFFFFFF);
			double[] d = SimPaletteDesign.labOf(palette.color(i) & 0xFFFFFF);

			double dev = Math.sqrt(sq(a[0] - d[0]) + sq(a[1] - d[1]) + sq(a[2] - d[2]));
			assertTrue(dev <= MAX_OKLAB_DEVIATION,
					"order " + i + " moved " + dev + " from its Fourier anchor");

			double dC = Math.abs(chroma(a) - chroma(d));
			assertTrue(dC <= MAX_CHROMA_DEVIATION,
					"order " + i + " chroma moved " + dC + " (simulator saturation lost)");

			// Hue is the family cue; skip it for near-grey anchors where it is noise.
			if (chroma(a) >= GREY_CHROMA && chroma(d) >= GREY_CHROMA) {
				double dH = Math.abs(wrapPi(hue(a) - hue(d)));
				assertTrue(dH <= MAX_HUE_DEVIATION_RAD,
						"order " + i + " hue moved " + Math.toDegrees(dH) + " deg (family lost)");
			}
		}
	}

	@Test
	@DisplayName("the simulator-readable palette is the default and reachable by id")
	void isDefault()
	{
		assertEquals(OrderKind.SIM_READABLE, Config.DEFAULT_KIND);
		assertEquals(OrderKind.SIM_READABLE, OrderKind.byId("sim_readable"));
		assertTrue(OrderKind.SIM_READABLE.palette() instanceof SimReadablePalette);
	}

	private static double sq(double v)
	{
		return v * v;
	}
}