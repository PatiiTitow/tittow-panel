package com.tittow.panel;

import com.tittow.panel.mixin.KeyMappingAccessor;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * "Auto-Schlagen": alle 0,1 Sekunden (2 Ticks) ein echter Linksklick auf das, was im Fadenkreuz ist: einen Block
 * oder ein Tier/Monster. Spieler, Dorfbewohner und Rüstungsständer lässt er in Ruhe,
 * in die Luft schlägt er nicht. Pausiert, solange ein Menü offen ist. An/Aus mit Numpad 7 oder im Panel.
 */
public final class AutoSchlagen {
	/** Alle 2 Ticks = alle 0,1 Sekunden. */
	private static final int ABSTAND = 2;

	private boolean an;
	private int warte;
	private long schlaege;

	public boolean istAn() {
		return an;
	}

	public void umschalten(Minecraft mc) {
		if (an) {
			aus(mc, "Auto-Schlagen: AUS (" + schlaege + " Schläge)");
		} else {
			an = true;
			warte = 0;
			schlaege = 0;
			melden(mc, "Auto-Schlagen: AN – alle 0,1 s auf das, was du anschaust. Aus mit Numpad 7.");
		}
	}

	public void aus(Minecraft mc, String text) {
		if (!an) {
			return;
		}
		an = false;
		if (text != null) {
			melden(mc, text);
		}
	}

	public void tick(Minecraft mc) {
		if (!an) {
			return;
		}
		LocalPlayer p = mc.player;
		if (p == null || mc.gameMode == null) {
			an = false;
			return;
		}
		if (mc.gui.screen() != null || !p.isAlive()) { // Menü offen oder tot: nicht schlagen
			return;
		}
		if (++warte < ABSTAND) {
			return;
		}
		warte = 0;
		// auf den Block oder das Tier/Monster, das du gerade anschaust (Spieler und Dorfbewohner nie)
		boolean ziel = mc.hitResult instanceof EntityHitResult t ? istGegner(p, t.getEntity())
				: mc.hitResult instanceof BlockHitResult b && b.getType() == HitResult.Type.BLOCK;
		if (ziel) {
			KeyMappingAccessor a = (KeyMappingAccessor) mc.options.keyAttack; // echter Linksklick
			a.tittow_setClickCount(a.tittow_getClickCount() + 1);
			schlaege++;
		}
	}

	/**
	 * Wird geschlagen? Alles, was lebt (Monster, Tiere, Pump-Tiere wie das Nilpferd, auch zahme), und die
	 * unsichtbaren Treffer-Kästen ("Interaction"), mit denen der Server seine eigenen Tiere baut.
	 * Nie: Spieler, Dorfbewohner und Händler, Rüstungsständer, das Reittier, auf dem du sitzt.
	 */
	private static boolean istGegner(LocalPlayer p, Entity e) {
		if (e instanceof Player || e instanceof AbstractVillager || e instanceof ArmorStand) {
			return false;
		}
		if (e == p.getVehicle() || e.hasPassenger(p)) {
			return false;
		}
		if (e instanceof Interaction i) {
			return i.getBbWidth() >= 0.4f && i.getBbHeight() >= 0.4f; // kleine Klick-Kästen (Knöpfe, Möbel-Teile) nicht
		}
		return e instanceof LivingEntity;
	}

	private static void melden(Minecraft mc, String text) {
		if (mc.player != null) {
			mc.player.sendOverlayMessage(Component.literal(text));
		}
	}
}
