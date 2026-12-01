package com.tittow.panel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Burg bauen, Abschnitt für Abschnitt (erst der Sockel, dann je 6 Blöcke Höhe):
 * 1. Vorbereiten: nachsehen, was im Abschnitt noch fehlt, und alles herstellen und brennen (Herstellen).
 * 2. Prüfen: Lager durchzählen. Fehlt noch etwas, hält er an und sagt, was fehlt.
 * 3. Bauen: Schicht für Schicht, in jeder Schicht eine Blocksorte nach der anderen. Die Sorte liegt in Slot 6
 *    (Versorgung legt nach), fehlt sie, holt er sie aus dem Funk-Terminal. Baritone baut nur diese Sorte.
 * Erst mal wird nur der Sockel (Abschnitt 1) gebaut, danach ist Schluss. "Sockel weiter bauen" macht nach einem Stopp weiter.
 */
final class BurgBau {
	private enum Schritt { VORBEREITEN, PRUEFEN, BAUEN, NACHSCHUB, REST, AUFRAEUMEN }

	private enum Zweck { KEINS, ZAEHLEN, HOLEN, HOLEN_ERDE, HOLEN_REST, ABLEGEN }

	/** Slot 5 (die Axt): solange gebaut wird, liegt dort Erde zum Hochbauen. */
	static final int GERUEST_SLOT = 1; // Slot 2: Erde fürs Gerüst (die goldenen Karotten liegen dann im Inventar)
	/** So weit über dem Abschnitt wird am Ende noch nach Gerüst-Erde gesucht. */
	private static final int GERUEST_HOEHE = 6;

	private final FunkTerminal terminal;
	private final Herstellen herstellen;
	private final Versorgung versorgung;
	private final Bereich einstellungen;

	private boolean an;
	private Schritt schritt;
	private Zweck zweck = Zweck.KEINS;
	private Bauplan plan;
	private BlockPos tor;
	private Direction vorne;
	private int von, bis;      // Höhen des Abschnitts
	private int y;             // aktuelle Schicht
	private List<Integer> sorten = List.of();
	private int sorteNr;       // Stelle in "sorten"
	private int index;         // Paletten-Nummer der Sorte, die gerade gebaut wird
	private Item item;
	private boolean baut;      // Baritone hat den Auftrag bekommen
	private int versuch;
	private int warte;
	private int aufpassTicks, letzterRest, stillstand;
	private int holVorher;
	private final java.util.Set<Integer> geholt = new java.util.HashSet<>();    // Sorten, die vor diesem Durchgang schon aus dem Terminal geholt wurden
	private final java.util.Set<Integer> lagerLeer = new java.util.HashSet<>(); // Sorten, von denen im Terminal gerade nichts kam
	/** Die Sorten, die gerade zusammen gebaut werden (je eine in Platz 6, 3, 4, 7 und 5), die erste ist "index". */
	private List<Integer> bauGruppe = new ArrayList<>();
	private int gruppeEnde;    // nach diesem Durchgang geht es bei sorten[gruppeEnde] weiter
	/** Hotbar-Plätze für Baublöcke: Slot 6, dann Slot 3, 4, 7 und 5 (wenn dort kein Werkzeug liegt). */
	private static final int[] BAU_SLOTS = { Versorgung.ERDE_SLOT, 2, 3, 6, 4 };
	private boolean erdeGeholt; // Gerüst-Erde schon geholt (nicht endlos nochmal)
	private Item werkzeugIn5;   // was vor dem Bauen im Erde-Platz (Slot 2) lag, z. B. die Karotten (kommt am Ende zurück)
	private int passStartRest;  // wie viele von der Sorte beim Start des Auftrags fehlten
	private boolean fortschrittInRunde; // hat die aktuelle Runde durch die Sorten etwas gebracht?
	private int runde;          // wievielte Runde in dieser Schicht
	private int nachholRunde;   // wie oft er am Schluss schon nachgeholt hat, was übersprungen wurde
	private Vec3 letztePos;     // wo er beim letzten Nachsehen stand (läuft er noch?)
	private long gesamt;          // Blöcke im ganzen Abschnitt (Sockel)
	private long fertigBeimStart;  // davon fertig, als das Bauen (diesmal) losging
	private long startZeit;        // wann das Bauen (diesmal) losging
	private long naechsteMeldung = Long.MAX_VALUE; // wann die nächste Fortschritts-Meldung kommt
	private static final long MELDUNG_ALLE = 5 * 60 * 1000L; // alle 5 Minuten
	private Map<String, Integer> start = Map.of(); // Sachen vom Start, die im Inventar bleiben (ohne Baumaterial)
	private int platzFehler;    // wie oft hintereinander das Platzmachen nicht geholfen hat
	/** Größe der Felder, in denen gebaut wird (16 x 16 Blöcke). */
	private static final int FELD = 16;
	private List<int[]> felder = List.of(); // Felder {x0, z0, x1, z1} im Bauplan, von außen nach innen
	private int feldNr;                     // Stelle in "felder"
	private int[] feld;                     // aktuelles Feld (null = gerade keins)
	private int feldRunde;                  // wievielte Runde im aktuellen Feld
	private boolean fortschrittImFeld;      // hat die Runde im Feld etwas gebracht?
	private List<Integer> schichtSorten = List.of(); // alle Sorten der aktuellen Höhe
	static final int SOCKEL = 0, MAUER = 1, INNEN = 2;
	private int teil = SOCKEL;              // was gebaut wird
	private boolean teilBau;                // Mauer oder Innengebäude: unten in Feldern rundherum, oben jeder hohe Teil einzeln
	private int turmAb = Bauplan.TURM_AB;   // ab dieser Höhe wird jeder hohe Teil (Turm) einzeln fertig gebaut
	/** Innengebäude: ab dieser Höhe stehen nur noch Kirche mit Mittelturm und die zwei Fassadentürme, jeder für sich. */
	private static final int INNEN_TURM_AB = 50;
	private String teilName = "Sockel";     // für die Meldungen im Chat
	private int[][] feldOffen;              // [Höhe - von][Feld]: wie viele Blöcke dort zuletzt noch fehlten
	private int[] laufFeld;                 // läuft gerade zu diesem Feld, weil es nicht geladen ist
	private int laufTicks;
	private boolean[] mauerNah;             // Stellen an der Mauer: nur dort sucht er nach Gerüst-Erde
	private BlockPos innenZiel;             // steht er außen: erst hierhin, auf die Innenseite
	private int innenTicks;
	private Vec3 innenPos;
	private int speicherTicks;
	/** Ab so wenig Leben sucht er Schutz (8 = 4 Herzen). */
	private static final float SCHUTZ_AB = 8f;
	/** Ab so viel Leben baut er weiter (14 = 7 Herzen). */
	private static final float WIEDER_FIT = 14f;
	private int schutz;                     // 0 = aus, 1 = baut sich ein, 2 = wartet und heilt
	private int schutzTicks;
	private List<BlockPos> schutzPlaetze = List.of();
	private int schutzNr, schutzRunde;
	private List<int[]> ringFelder = List.of();  // die Felder der Mauer (bis Höhe 19), im Kreis
	private int[] gruppenStart;                  // innen: wo in ringFelder die Hallen und die Kirche anfangen (null = eine Gruppe)
	private int gruppe;                          // innen: 0 = Hallen an der Mauer, 1 = Kirche
	private List<int[]> turmFelder = List.of();  // die einzelnen Türme (ab Höhe 20), im Kreis
	private int turm = -1;                  // an welchem Turm er gerade baut (-1 = an der Mauer)
	/** Bis auf diese Höhe (Füße) steigt er nach einem Turm wieder runter: oben auf die Mauer. */
	private static final int ABSTIEG_BIS = 18;
	private boolean abstieg;                // steigt gerade über eine Erd-Treppe runter
	private BlockPos abstiegGeht;           // die nächste Stufe, zu der er gerade geht
	private int[] abstiegVon;               // der Turm, von dem er runtersteigt (nicht wieder hinein)
	private int abstiegTicks, abstiegFehler, abstiegSetzt;
	private int abstiegZiel = ABSTIEG_BIS;   // bis auf diese Höhe (Füße) geht die Erd-Treppe
	private boolean aufraeumenNachAbstieg;  // erst runter, dann das Gerüst abbauen
	/** Mit so viel Leben springt er vom Turm (18 = 9 Herzen). Der tiefste Sprung kostet ohne Schutz bis zu 7,5 Herzen. */
	private static final float SPRUNG_LEBEN = 18f;
	/** So tief darf er beim Sprung vom Turm fallen. */
	private static final int SPRUNG_TIEFE = 20;
	private int sprung;                     // 0 = aus, 1 = wartet auf genug Leben, 2 = springt gerade
	private BlockPos sprungZiel;            // wo er unten auf der Mauer landen soll
	private int sprungTicks;
	private Object altFallHoehe;            // Baritones Fallhöhe von vorher, kommt nach dem Sprung zurück
	private boolean schichtAngesagt;        // "Höhe ..." schon in den Chat geschrieben
	private int slotWarte;                  // Ticks gewartet, bis der Block in Slot 6 liegt
	private int nachbessern;                // wie oft nach dem Aufräumen schon nachgebessert wurde
	private int ausweichVersuche;  // so oft schon ausgewichen, seit er zuletzt etwas gesetzt hat (nach 2 Mal: nächste Sorte)
	private int ausweichWeit;      // wie weit er diesmal weggeht (3-4 oder 6-8 Blöcke)
	private Vec3 anker;            // wo er stand, als er zuletzt etwas gesetzt hat (zittert er dort nur hin und her?)
	private int ausweichTicks = -1; // >= 0: weicht gerade aus (springen, ein Stück weggehen)
	private Vec3 ausweichStart;     // wo er beim Ausweichen losging
	private final java.util.Set<Integer> leer = new java.util.HashSet<>(); // Sorten, die im Terminal wirklich alle sind
	private final java.util.Set<Integer> nachgecraftet = new java.util.HashSet<>(); // dafür schon Nachschub hergestellt
	private Object altWegwerf;  // Baritones Liste der "Wegwerf-Blöcke", wird am Ende zurückgestellt
	private final Map<String, Object> alteZeiten = new HashMap<>(); // Baritone-Einstellungen von vorher, kommen am Ende zurück

	/**
	 * Baritone-Einstellungen, die nur beim Bauen gelten:
	 * - Rechenzeiten für Wege (Millisekunden), länger als normal;
	 * - falsche Erde (vom Hochbauen) darf er abbauen, auch wenn er obendrauf steht. Sonst bleibt Gerüst-Erde dort
	 *   liegen, wo eigentlich ein anderer Block hin soll. Alles andere baut er weiterhin nicht ab.
	 */
	private static Map<String, Object> bauEinstellungen() {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("primaryTimeoutMS", 2000L);
		m.put("failureTimeoutMS", 6000L);
		m.put("planAheadPrimaryTimeoutMS", 6000L);
		m.put("planAheadFailureTimeoutMS", 10000L);
		m.put("allowBreakAnyway", new ArrayList<>(List.of(Blocks.DIRT)));
		m.put("breakFromAbove", true);
		m.put("goalBreakFromAbove", true);
		m.put("blockPlacementPenalty", 40.0); // lieber ein Stück laufen, als neue Gerüst-Erde zu setzen
		return m;
	}

	BurgBau(FunkTerminal terminal, Herstellen herstellen, Versorgung versorgung, Bereich einstellungen) {
		this.terminal = terminal;
		this.herstellen = herstellen;
		this.versorgung = versorgung;
		this.einstellungen = einstellungen;
	}

	boolean laeuft() {
		return an;
	}

	boolean imMenue() {
		return terminal.laeuft() || herstellen.imMenue();
	}

	/** Name des Abschnitts für den Chat, z. B. "den Sockel" oder "Abschnitt 3 (Höhe 10–15)". */
	static String name(int nr, int[] a) {
		return nr == 0 ? "den Sockel" : "Abschnitt " + (nr + 1) + " (Höhe " + a[0] + "–" + a[1] + ")";
	}

	String starten(Minecraft mc, BlockPos tor, Direction vorne) {
		LocalPlayer p = mc.player;
		if (p == null || mc.level == null) {
			return "";
		}
		plan = Bauplan.laden();
		if (plan == null) {
			return "Der Bauplan fehlt in der Mod.";
		}
		teil = SOCKEL;
		teilBau = false;
		teilName = "Sockel";
		feldOffen = null;
		laufFeld = null;
		turm = -1;
		abstieg = false;
		List<int[]> abschnitte = plan.abschnitte();
		int nr = einstellungen.burgBauAbschnitt;
		if (nr >= 1) { // erst mal wird nur der Sockel gebaut
			// steht er wirklich ganz? Sonst (z. B. Löcher) nochmal nachbessern
			long fehlt = summe(nochZuBauen(mc, plan, tor, vorne, abschnitte.get(0)[0], abschnitte.get(0)[1]));
			if (fehlt == 0) {
				return "Der Sockel ist schon fertig gebaut.";
			}
			chat(p, "Am Sockel fehlen noch " + zahl(fehlt) + " Blöcke (z. B. Löcher) – er bessert nach.");
			nr = 0;
			einstellungen.burgBauAbschnitt = 0;
			einstellungen.speichern();
		}
		this.tor = tor;
		this.vorne = vorne;
		von = abschnitte.get(nr)[0];
		bis = abschnitte.get(nr)[1];
		an = true;
		einstellungen.burgBauen = true;
		einstellungen.speichern();
		// Baumaterial, das noch vom letzten Mal im Inventar liegt, zählt nicht als "eigene Sachen": das kommt
		// beim Ablegen mit ins Terminal, sonst wird das Inventar mit der Zeit voll und er kann nichts mehr holen.
		start = new HashMap<>(FunkTerminal.inventar(p));
		for (BlockState s : plan.zustaende) {
			start.remove(FunkTerminal.schluessel(new ItemStack(s.getBlock().asItem())));
		}
		zweck = Zweck.KEINS;
		baut = false;
		warte = 0;
		Map<String, Long> noch = nochZuBauen(mc);
		chat(p, "Sockel bauen: erst wird alles dafür hergestellt und gebrannt, dann gebaut.");
		if (noch.isEmpty()) {
			abschnittFertig(mc);
			return "";
		}
		schritt = Schritt.VORBEREITEN;
		herstellen.starten(mc, noch, name(nr, abschnitte.get(nr)));
		return "Sockel bauen läuft.";
	}

	/** Baut die Mauer mit Türmen (Außenmauer, Ecktürme, Mauertürme, Tor) vom Sockel bis ganz oben. Das Innere bleibt frei. */
	String mauerStarten(Minecraft mc, BlockPos tor, Direction vorne) {
		return teilStarten(mc, tor, vorne, MAUER);
	}

	/**
	 * Baut die Innengebäude (Kirche, Mittelturm, Fassade, Hallen, Hof – alles innerhalb der Mauer). Bis Höhe 49 erst die
	 * Hallen an der Mauer ganz, dann die Kirche, jeweils Schicht für Schicht in Feldern im Kreis herum (so läuft er oben
	 * auf dem Gebauten weiter und muss nicht über den leeren Hof). Ab Höhe 50 jeden hohen Teil einzeln von unten bis oben.
	 */
	String innenStarten(Minecraft mc, BlockPos tor, Direction vorne) {
		return teilStarten(mc, tor, vorne, INNEN);
	}

	private String teilStarten(Minecraft mc, BlockPos tor, Direction vorne, int welcher) {
		LocalPlayer p = mc.player;
		if (p == null || mc.level == null) {
			return "";
		}
		plan = Bauplan.laden();
		if (plan == null) {
			return "Der Bauplan fehlt in der Mod.";
		}
		teil = welcher;
		teilBau = true;
		boolean innen = teil == INNEN;
		teilName = innen ? "Innengebäude" : "Mauer mit Türmen";
		turmAb = innen ? INNEN_TURM_AB : Bauplan.TURM_AB;
		feldOffen = null;
		laufFeld = null;
		this.tor = tor;
		this.vorne = vorne;
		von = plan.sockel;
		bis = innen ? plan.innenOben() : plan.mauerOben();
		schutz = 0;
		innenZiel = null;
		turm = -1;
		abstieg = false;
		abstiegGeht = null;
		aufraeumenNachAbstieg = false;
		sprung = 0;
		Erdspur.fuerBurg(tor);
		mauerNahMachen();
		if (!sockelSteht(mc)) { // gleiche Koordinaten, aber andere Welt (z. B. Spawn): sonst zählt er alles als fehlend
			return "Hier steht die Burg nicht. Bist du in der richtigen Welt? Geh zur Burg und klick nochmal.";
		}
		Map<String, Long> noch = nochZuBauen(mc);
		if (noch.isEmpty() && (innen || geruestBloecke(mc) == 0)) { // steht noch Gerüst, läuft er durch und räumt es weg
			offenMerken(false);
			return innen ? "Die Innengebäude stehen schon komplett." : "Die Mauer mit Türmen steht schon komplett.";
		}
		an = true;
		Erdspur.aktiv(true);
		offenMerken(true);
		start = new HashMap<>(FunkTerminal.inventar(p));
		for (BlockState s : plan.zustaende) {
			start.remove(FunkTerminal.schluessel(new ItemStack(s.getBlock().asItem())));
		}
		start.remove(FunkTerminal.schluessel(new ItemStack(Items.DIRT))); // Erde über 5 Stapel darf ins Funk-Terminal
		platzFehler = 0;
		zweck = Zweck.KEINS;
		baut = false;
		warte = 0;
		long offen = summe(noch);
		chat(p, innen && offen <= REST_BIS
				? teilName + ": §eEs fehlen nur noch " + zahl(offen) + " Blöcke.§r Er holt das Material und setzt nur noch den Rest. Die Erde bleibt liegen."
				: offen > 0
				? teilName + ": §eEs fehlen noch " + zahl(offen) + " Blöcke.§r Er prüft das Material, stellt her, was noch fehlt, und baut dann "
						+ (innen ? "erst die Hallen an der Mauer, dann die Kirche, jeweils Höhe für Höhe im Kreis herum. Ab Höhe " + turmAb
								+ " baut er Kirche mit Mittelturm und die Fassadentürme einzeln fertig."
								: "die Löcher von unten nach oben zu.")
				: teilName + ": Es fehlt kein Block mehr, er räumt nur noch das Gerüst weg.");
		falscheUebersicht(mc, p);
		schritt = Schritt.VORBEREITEN;
		herstellen.starten(mc, noch, innen ? "die Innengebäude" : "die Mauer mit Türmen");
		return innen ? "Innengebäude bauen läuft." : "Mauer bauen läuft.";
	}

	/** Merkt sich, ob dieser Teil angefangen und noch nicht fertig ist (dann heißt der Knopf „… weiter“). */
	private void offenMerken(boolean offen) {
		if (teil == INNEN) {
			einstellungen.burgInnen = offen;
		} else {
			einstellungen.burgBauen = offen;
		}
		einstellungen.speichern();
	}

	/** Der Knopf, mit dem es nach einem Stopp weitergeht (für die Chat-Meldungen). */
	String weiterKnopf() {
		return teil == INNEN ? "„Innen weiter“" : teilBau ? "„Mauer weiter“" : "„Sockel weiter bauen“";
	}

	void stoppen(Minecraft mc, String grund) {
		if (!an) {
			return;
		}
		an = false;
		laufFeld = null;
		innenZiel = null;
		abstieg = false;
		abstiegGeht = null;
		aufraeumenNachAbstieg = false;
		sprung = 0;
		restAnhalten(mc);
		fallHoeheZurueck();
		schutz = 0;
		Erdspur.aktiv(false);
		Mauerstand.speichern();
		if (ausweichTicks >= 0 || hochTicks >= 0) {
			mc.options.keyJump.setDown(false); // Springen loslassen
			ausweichTicks = -1;
			hochTicks = -1;
		}
		naechsteMeldung = Long.MAX_VALUE; // keine Fortschritts-Meldungen mehr
		herstellen.stoppen(mc, null);
		terminal.abbrechen();
		BaritoneRahmen.befehl("stop");
		einstellungenZurueck();
		werkzeugZurueck(mc, mc.player); // Axt wieder in Slot 5
		if (grund != null && mc.player != null) {
			chat(mc.player, grund);
		}
	}

	// ---- Schutz: gestorben oder wenig Leben -----------------------------------------------------

	/** Gestorben? Dann sofort anhalten und sagen, wo die Sachen liegen. */
	boolean todPruefen(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (!an || p == null || p.isAlive() && p.getHealth() > 0) {
			return false;
		}
		BlockPos wo = p.blockPosition();
		stoppen(mc, "§cDu bist gestorben bei " + wo.getX() + " " + wo.getY() + " " + wo.getZ()
				+ ".§r Bauen angehalten. Hol deine Sachen und klick dann " + weiterKnopf() + ".");
		return true;
	}

	/** Steht der Schutz schon (dann darf er essen)? */
	boolean schutzSteht() {
		return schutz == 2;
	}

	/** Bei 4 Herzen oder weniger: einbauen und warten, bis er wieder fit ist. true = solange nicht weiterbauen. */
	boolean schutzTick(Minecraft mc, LocalPlayer p) {
		if (!an || mc.gameMode == null || mc.level == null) {
			return false;
		}
		if (schutz == 0) {
			if (p.getHealth() > SCHUTZ_AB || schritt != Schritt.BAUEN && schritt != Schritt.REST && schritt != Schritt.AUFRAEUMEN || imMenue()) {
				return false;
			}
			BaritoneRahmen.befehl("stop");
			if (ausweichTicks >= 0 || hochTicks >= 0) {
				mc.options.keyJump.setDown(false);
				ausweichTicks = -1;
				hochTicks = -1;
			}
			baut = false;
			restAnhalten(mc); // den Block versucht er danach nochmal
			laufFeld = null;
			innenZiel = null;
			abstiegGeht = null; // die Erd-Treppe macht er danach weiter
			if (sprung == 2) { // mitten im Sprung: danach nochmal von oben ansetzen
				fallHoeheZurueck();
				sprung = 1;
				sprungTicks = 0;
			}
			schutz = 1;
			schutzTicks = 0;
			schutzPlaetze = List.of();
			schutzNr = 0;
			schutzRunde = 0;
			chat(p, "§eNur noch " + herzen(p) + " Herzen:§r Er baut sich einen Schutz aus Erde und wartet, bis er wieder fit ist.");
			return true;
		}
		schutzTicks++;
		if (schutz == 1) {
			if (p.onGround() || schutzTicks >= 40) { // erst landen, dann einbauen
				if (schutzTicks % 2 == 0) {
					schutzSetzen(mc, p);
				}
			}
			return true;
		}
		float leben = p.getHealth();
		if (leben >= WIEDER_FIT || schutzTicks > 20 * 180 && leben > SCHUTZ_AB) {
			schutz = 0;
			chat(p, "Wieder " + herzen(p) + " Herzen: Er baut weiter.");
			warte = 10;
			if (schritt == Schritt.AUFRAEUMEN && aufraeumenAuftrag()) {
				warte = 40;
			}
			return false;
		}
		if (schutzTicks > 20 * 180) {
			stoppen(mc, "§cNach 3 Minuten im Schutz immer noch nur " + herzen(p) + " Herzen.§r Bauen angehalten, sieh bitte nach. "
					+ weiterKnopf() + " macht danach weiter.");
			return true;
		}
		return true;
	}

	private static String herzen(LocalPlayer p) {
		return String.format(Locale.GERMANY, "%.1f", p.getHealth() / 2f).replace(",0", "");
	}

	/** Setzt rund um ihn Erde: 4 Seiten an den Füßen, 4 am Kopf, 1 oben drauf. */
	private void schutzSetzen(Minecraft mc, LocalPlayer p) {
		if (schutzPlaetze.isEmpty()) {
			BlockPos f = p.blockPosition();
			List<BlockPos> l = new ArrayList<>();
			for (BlockPos ebene : List.of(f, f.above())) {
				for (Direction d : Direction.Plane.HORIZONTAL) {
					l.add(ebene.relative(d));
				}
			}
			l.add(f.above(2));
			schutzPlaetze = l;
		}
		if (schutzNr >= schutzPlaetze.size()) {
			if (++schutzRunde >= 2) { // zweite Runde: was vorher noch keinen Nachbarn hatte
				schutz = 2;
				schutzTicks = 0;
				return;
			}
			schutzNr = 0;
		}
		int slot = erdeInHotbar(p);
		if (slot < 0) {
			chat(p, "Keine Erde in der Hotbar: Er bleibt stehen und wartet ohne Schutz.");
			schutz = 2;
			schutzTicks = 0;
			return;
		}
		BlockPos pos = schutzPlaetze.get(schutzNr++);
		if (!mc.level.getBlockState(pos).canBeReplaced()
				|| p.getBoundingBox().intersects(pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1, pos.getY() + 1, pos.getZ() + 1)) {
			return;
		}
		erdeSetzen(mc, p, pos);
	}

	/** Setzt einen Block Erde an diese Stelle, angelehnt an einen festen Nachbarn. false = keine Erde oder kein Nachbar. */
	private boolean erdeSetzen(Minecraft mc, LocalPlayer p, BlockPos pos) {
		int slot = erdeInHotbar(p);
		if (slot < 0) {
			return false;
		}
		for (Direction d : Direction.values()) {
			BlockPos n = pos.relative(d);
			if (mc.level.getBlockState(n).getCollisionShape(mc.level, n).isEmpty() || mc.level.getBlockEntity(n) != null) {
				continue;
			}
			Direction seite = d.getOpposite();
			Vec3 klick = Vec3.atCenterOf(n).add(seite.getStepX() * 0.5, seite.getStepY() * 0.5, seite.getStepZ() * 0.5);
			int alt = p.getInventory().getSelectedSlot();
			p.getInventory().setSelectedSlot(slot);
			mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, new BlockHitResult(klick, seite, n, false));
			p.getInventory().setSelectedSlot(alt);
			return true;
		}
		return false;
	}

	/** Slot 5, sonst Slot 6, sonst eine andere Stelle in der Hotbar mit Erde (nie Slot 9). -1 = keine. */
	private static int erdeInHotbar(LocalPlayer p) {
		Inventory inv = p.getInventory();
		if (inv.getItem(GERUEST_SLOT).is(Items.DIRT)) {
			return GERUEST_SLOT;
		}
		for (int i = 0; i < 8; i++) {
			if (inv.getItem(i).is(Items.DIRT)) {
				return i;
			}
		}
		return -1;
	}

	void tick(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (!an || p == null || mc.level == null) {
			return;
		}
		if (teilBau && ++speicherTicks >= 600) { // alle 30 Sekunden die Gerüst-Liste sichern
			speicherTicks = 0;
			Erdspur.speichern();
			Mauerstand.speichern(); // was schon steht
		}
		if (schritt == Schritt.VORBEREITEN) {
			if (herstellen.laeuft()) {
				herstellen.tick(mc);
				return;
			}
			if (!herstellen.zuEndeGelaufen()) {
				stoppen(mc, "Herstellen wurde abgebrochen – Bauen angehalten. " + weiterKnopf() + " startet neu.");
				return;
			}
			schritt = Schritt.PRUEFEN;
			zweck = Zweck.ZAEHLEN;
			terminal.zaehlen(mc);
			return;
		}
		if (schritt == Schritt.NACHSCHUB) { // eine Sorte war alle: erst nachcraften, dann weiterbauen
			if (herstellen.laeuft()) {
				herstellen.tick(mc);
				return;
			}
			nachschubEnde(mc, p);
			return;
		}
		if (terminal.laeuft()) {
			String m = terminal.tick(mc);
			if (m != null) {
				nachTerminal(mc, p, m);
			}
			return;
		}
		if ((schritt == Schritt.BAUEN || schritt == Schritt.REST || schritt == Schritt.AUFRAEUMEN) && System.currentTimeMillis() >= naechsteMeldung) {
			fortschrittMelden(mc, p); // alle 5 Minuten: wie viel Prozent fertig, wie lange noch
		}
		if (warte > 0) {
			warte--;
			return;
		}
		if (sprung > 0) {
			springen(mc, p);
			return;
		}
		if (abstieg) {
			absteigen(mc, p);
			return;
		}
		if (schritt == Schritt.BAUEN) {
			bauen(mc, p);
		} else if (schritt == Schritt.REST) {
			restBauen(mc, p);
		} else if (schritt == Schritt.AUFRAEUMEN) {
			aufraeumen(mc, p);
		}
	}

	private void nachTerminal(Minecraft mc, LocalPlayer p, String meldung) {
		Zweck z = zweck;
		zweck = Zweck.KEINS;
		warte = 5;
		if (z == Zweck.ZAEHLEN) {
			if (!meldung.startsWith("OK")) {
				stoppen(mc, meldung);
				return;
			}
			pruefen(mc, p);
		} else if (z == Zweck.ABLEGEN) {
			if (meldung.startsWith("OK")) {
				platzFehler = 0; // es ist wieder Platz im Inventar
			}
		} else if (z == Zweck.HOLEN_ERDE) {
			// Erde fürs Gerüst geholt (oder keine da): weiter wie gehabt
		} else if (z == Zweck.HOLEN_REST) {
			if (FunkTerminal.anzahl(p, item) == 0) { // nichts bekommen: diese Sorte auslassen
				leer.add(index);
				chat(p, "§e" + new ItemStack(item).getHoverName().getString() + " kam nicht aus dem Funk-Terminal§r – diese Blöcke lässt er aus.");
			}
		} else if (z == Zweck.HOLEN) {
			geholt.add(index);
			int jetzt = FunkTerminal.anzahl(p, item);
			if (jetzt > holVorher) {
				platzFehler = 0;
				return;
			}
			lagerLeer.add(index); // nichts mehr gekommen: nicht ständig nochmal versuchen
			if (jetzt > 0) {
				return; // ein Rest ist noch da, den verbaut er erst
			}
			if (FunkTerminal.freiePlaetze(p) <= 5) {
				// kein Platz im Inventar: erst ablegen, dann nochmal holen
				geholt.remove(index);
				lagerLeer.remove(index);
				platzMachen(mc);
				return;
			}
			// im Terminal ist wirklich nichts mehr davon: erst versuchen, Nachschub herzustellen
			if (nachschubStarten(mc, p)) {
				return;
			}
			// geht auch nicht: diese Sorte auslassen und mit den anderen weiterbauen
			leer.add(index);
			chat(p, "§e" + new ItemStack(item).getHoverName().getString() + " ist im Funk-Terminal alle§r – er baut mit den anderen Sorten weiter.");
			if (baut) {
				BaritoneRahmen.befehl("stop");
				baut = false;
			}
			// die Gruppe wird neu zusammengestellt, ohne diese Sorte (die anderen holt er nicht nochmal)
			warte = 10;
		}
	}

	/**
	 * Eine Sorte ist im Funk-Terminal alle: Bauen kurz anhalten und aus den Rohstoffen im Terminal alles nachcraften
	 * bzw. brennen, was noch fehlt (nicht nur diese Sorte, damit er nicht bei jeder Sorte einzeln losmuss).
	 * Pro Sorte nur einmal je Start. Roter Beton geht nicht (das Pulver muss ins Wasser). false = kein Nachschub möglich.
	 */
	private boolean nachschubStarten(Minecraft mc, LocalPlayer p) {
		String id = plan.ids[index];
		if (nachgecraftet.contains(index) || Herstellen.WASSER.containsKey(id)) {
			return false;
		}
		nachgecraftet.add(index);
		if (baut) {
			BaritoneRahmen.befehl("stop");
			baut = false;
		}
		Map<String, Long> noch = nochZuBauen(mc);
		if (noch.isEmpty()) {
			return false;
		}
		chat(p, "§e" + new ItemStack(item).getHoverName().getString() + " ist im Funk-Terminal alle§r – er stellt Nachschub her"
				+ " (aus den Rohstoffen im Terminal) und baut dann weiter.");
		schritt = Schritt.NACHSCHUB;
		herstellen.starten(mc, noch, "den Nachschub für " + teilWen());
		return true;
	}

	/** Nachschub fertig (oder ging nicht): Baritone wieder aufs Bauen stellen und mit derselben Sorte weitermachen. */
	private void nachschubEnde(Minecraft mc, LocalPlayer p) {
		schritt = Schritt.BAUEN;
		// Herstellen stellt Baritone am Ende aufs Abbauen: das darf er beim Bauen nicht (sonst reißt er Fertiges ein)
		BaritoneRahmen.einstellung("allowBreak", false);
		BaritoneRahmen.einstellung("allowPlace", true);
		BaritoneRahmen.kameraFolgen();
		if (!herstellen.zuEndeGelaufen()) {
			chat(p, "Nachschub herstellen ging nicht ganz – er baut mit dem weiter, was da ist.");
		}
		geholt.clear();
		lagerLeer.clear();
		platzFehler = 0;
		slotWarte = 0;
		warte = 10;
	}

	/** Nach dem Herstellen: ist jetzt alles für den Abschnitt da? Sonst sagen, was fehlt, und mit dem bauen, was da ist. */
	private void pruefen(Minecraft mc, LocalPlayer p) {
		Map<String, Long> da = new HashMap<>(terminal.bestand());
		for (int i = 0; i < 36; i++) {
			ItemStack s = p.getInventory().getItem(i);
			if (!s.isEmpty()) {
				da.merge(BuiltInRegistries.ITEM.getKey(s.getItem()).toString(), (long) s.getCount(), Long::sum);
			}
		}
		Map<String, Long> fehlt = new LinkedHashMap<>();
		for (Map.Entry<String, Long> e : nochZuBauen(mc).entrySet()) {
			long hab = da.getOrDefault(e.getKey(), 0L);
			if (hab < e.getValue()) {
				fehlt.put(e.getKey(), e.getValue() - hab);
			}
		}
		if (!fehlt.isEmpty()) {
			chat(p, "§cFür " + teilWen() + " fehlt noch Material:§r");
			for (Map.Entry<String, Long> e : fehlt.entrySet()) {
				p.sendSystemMessage(Component.literal(" §c✘ ").append(new ItemStack(Herstellen.item(e.getKey())).getHoverName())
						.append(Component.literal("§7: fehlen " + String.format(Locale.GERMANY, "%,d", e.getValue()))));
			}
			chat(p, "Er baut trotzdem schon mit dem, was da ist. Geht eine Sorte aus, craftet er nach, so weit die Rohstoffe reichen."
					+ " Den Rest bitte besorgen und danach " + weiterKnopf() + " klicken.");
		} else {
			chat(p, "§aAlles da.§r Jetzt wird gebaut, Schicht für Schicht.");
		}
		// Baritone: nichts abbauen (sonst reißt es Fertiges wieder ein), keine eigenen Blöcke zum Hochbauen benutzen
		BaritoneRahmen.einstellung("allowInventory", false);
		BaritoneRahmen.kameraFolgen(); // Kamera schaut, wohin er läuft und baut
		BaritoneRahmen.einstellung("allowBreak", false);
		BaritoneRahmen.einstellung("allowPlace", true);
		BaritoneRahmen.einstellung("buildInLayers", false);
		BaritoneRahmen.einstellung("okIfWater", false);
		// mehr Zeit zum Wegrechnen (sonst nur halbe, blaue Wege und Hin und Her) und falsche Erde abbauen dürfen
		for (Map.Entry<String, Object> e : bauEinstellungen().entrySet()) {
			if (!alteZeiten.containsKey(e.getKey())) {
				Object alt = BaritoneRahmen.einstellungLesen(e.getKey());
				if (alt != null) {
					alteZeiten.put(e.getKey(), alt);
				}
			}
			BaritoneRahmen.einstellung(e.getKey(), e.getValue());
		}
		if (altWegwerf == null) {
			altWegwerf = BaritoneRahmen.einstellungLesen("acceptableThrowawayItems");
		}
		// zum Hochbauen (Gerüst) nur Erde benutzen. Die liegt in Slot 5, die Axt kommt solange nach oben ins Inventar.
		BaritoneRahmen.einstellung("acceptableThrowawayItems", new ArrayList<Item>(List.of(Items.DIRT)));
		if (enthaeltLava()) {
			chat(p, "Hinweis: Die Lava im Brunnen setzt der Bot nicht, die kommt am Ende per Eimer.");
		}
		schritt = Schritt.BAUEN;
		fortschrittStarten(mc, p);
		// fertige Schichten überspringt er von selbst (er schaut in der Welt nach, was schon steht)
		nachholRunde = 0;
		y = von;
		if (einstellungen.burgBauSchicht > von) {
			chat(p, "Er macht da weiter, wo er aufgehört hat (zuletzt Höhe " + einstellungen.burgBauSchicht + "). Was schon steht, überspringt er.");
		}
		sorteNr = 0;
		sorten = List.of();
		felder = teilBau ? List.of() : felderMachen();
		if (teilBau) {
			ringFelder = ringFelderMachen();
			turmFelder = plan.hoheTeile(turmAb, teil == MAUER);
			feldOffen = new int[bis - von + 1][];
			for (int yy = von; yy <= bis; yy++) {
				List<int[]> f = felderFuer(yy);
				feldOffen[yy - von] = new int[f.size()];
				for (int nr = 0; nr < f.size(); nr++) {
					feldOffen[yy - von][nr] = feldZaehlen(mc, yy, f.get(nr)); // geladen: nachsehen, sonst der gemerkte Stand
				}
			}
			Mauerstand.speichern();
			lochUebersicht(p);
			mauerNahMachen();
			nurRest = teil == INNEN && offenGesamt(mc) <= REST_BIS;
			if (nurRest) { // nur noch ein paar Blöcke: die setzt er gleich einzeln (kein Runtersteigen über Erde)
				turm = -1;
				felder = ringFelder;
			} else {
				vonVorn(mc, p);
			}
		}
		schichtSorten = sortenDerSchicht(y);
		feldNr = feldAnfang();
		feld = null;
		schichtAngesagt = false;
		slotWarte = 0;
		runde = 0;
		fortschrittInRunde = false;
		baut = false;
		// alles vom letzten Mal vergessen (sonst holt er für die erste Sorte nichts und Baritone hat kein Material)
		geholt.clear();
		lagerLeer.clear();
		bauGruppe = new ArrayList<>();
		erdeGeholt = false;
		platzFehler = 0;
		leer.clear();
		nachgecraftet.clear();
		nachbessern = 0;
		ausweichVersuche = 0;
		ausweichTicks = -1;
		hochVersucht.clear();
		vorFeldVergessen();
		restGemacht = false;
		if (nurRest) {
			nurRest = false;
			restStarten(mc, p);
		}
	}

	private boolean enthaeltLava() {
		for (int yy = von; yy <= bis; yy++) {
			for (int z = 0; z < plan.l; z++) {
				for (int x = 0; x < plan.w; x++) {
					if (gehoert(x, z) && plan.ids[plan.index(x, yy, z)].equals("minecraft:lava")) {
						return true;
					}
				}
			}
		}
		return false;
	}

	// ---- Bauen ---------------------------------------------------------------------------

	private void bauen(Minecraft mc, LocalPlayer p) {
		if (ausweichTicks >= 0) {
			ausweichen(mc, p);
			return;
		}
		if (hochTicks >= 0) {
			hochsetzen(mc, p);
			return;
		}
		if (laufFeld != null) { // unterwegs zu einem Feld, das noch nicht geladen ist
			boolean da = feldGeladen(mc, laufFeld);
			if (da || ++laufTicks > 20 * 60) {
				BaritoneRahmen.befehl("stop");
				laufFeld = null;
				if (!da) {
					feldNr++; // kommt nicht hin: das holt er in der nächsten Runde nach
				}
				warte = 10;
			}
			return;
		}
		if (innenZiel != null) { // stand außen: erst auf die Innenseite, damit das Gerüst innen entsteht
			innenTicks++;
			boolean da = p.position().distanceTo(Vec3.atBottomCenterOf(innenZiel)) < 1.5;
			boolean steht = false;
			if (innenTicks % 40 == 0) {
				steht = p.position().distanceTo(innenPos) < 0.5;
				innenPos = p.position();
			}
			if (da || steht || innenTicks > 20 * 20) {
				BaritoneRahmen.befehl("stop");
				innenZiel = null;
				warte = 5;
			}
			return;
		}
		if (baut) {
			gruppeNachlegen(mc, p);
			if (BaritoneRahmen.bautGerade()) {
				if (FunkTerminal.inventarVoll(p)) {
					platzMachen(mc); // ins Funk-Terminal: das Baumaterial bleibt, 5 Stapel Gerüst-Erde auch
					return;
				}
				if (aufpassTicks % 40 == 0 && !geruestErde(mc, p)) {
					return;
				}
				if (++aufpassTicks % 40 == 0) {
					// geht eine Sorte der Gruppe zur Neige: nachholen (Baritone baut solange mit den anderen weiter)
					for (int j : bauGruppe) {
						Item it = plan.zustaende[j].getBlock().asItem();
						int hab = FunkTerminal.anzahl(p, it);
						if (hab < 16 && !lagerLeer.contains(j) && fehlenHier(mc, j) > hab) {
							index = j;
							item = it;
							holen(mc, p);
							return;
						}
					}
				}
				aufpassen(mc);
				return;
			}
			// Baritone ist fertig (oder kommt nicht weiter): weiter mit den nächsten Sorten im Feld. Was von diesen Sorten
			// noch fehlt, kommt in der nächsten Runde dran (dann haben die Blöcke oft schon Nachbarn, an die er sie setzen kann).
			baut = false;
			if (rest(mc) < passStartRest) {
				fortschrittInRunde = true;
				fortschrittImFeld = true;
			}
			sorteNr = gruppeEnde;
			geholt.clear();
			warte = 10;
			return;
		}
		// nächste Sorte im Feld, nächstes Feld bzw. nächste Schicht
		if (hochNachSchicht) { // neue Höhe: steht er auf einer Stelle, wo jetzt ein Block hin soll? Hochspringen, Block unter sich
			int r = hochsetzenStarten(mc, p);
			if (r == 2) {
				return; // holt erst den passenden Block
			}
			hochNachSchicht = false;
			if (r == 1) {
				return;
			}
		}
		while (true) {
			if (feld == null) {
				if (feldNr >= feldEnde()) {
					// alle Felder der Schicht durch. Fehlt noch etwas und hat die Runde etwas gebracht: nochmal alle Felder.
					int offen = schichtRest(mc);
					if (offen > 0 && fortschrittInRunde) {
						feldNr = feldAnfang();
						runde++;
						fortschrittInRunde = false;
						vorFeldVergessen();
						continue;
					}
					if (offen > 0) {
						chat(p, "In Höhe " + y + " fehlen noch " + offen + " Blöcke, da kommt er gerade nicht hin – die holt er am Schluss nach.");
					}
					naechsteSchicht(mc, p);
					return;
				}
				if (teilBau && !feldGeladen(mc, felder.get(feldNr))) {
					if (feldOffen[y - von][feldNr] == 0) { // weit weg, aber dort steht schon alles
						feldNr++;
						continue;
					}
					zumFeldLaufen(felder.get(feldNr));
					return;
				}
				feld = felder.get(feldNr);
				sorten = sortenImFeld(mc);
				sorteNr = 0;
				feldRunde = 0;
				fortschrittImFeld = false;
				if (sorten.isEmpty()) { // in diesem Feld steht schon alles
					feldVerlassen(mc);
				} else if (teilBau && nachInnen(mc, p, feld)) {
					return;
				}
				continue;
			}
			if (sorteNr >= sorten.size()) {
				// Feld einmal durch: hat es etwas gebracht und fehlt noch etwas, nochmal (höchstens 3 Mal), sonst nächstes Feld
				List<Integer> noch = sortenImFeld(mc);
				if (fortschrittImFeld && feldRunde < 2 && !noch.isEmpty()) {
					sorten = noch;
					sorteNr = 0;
					feldRunde++;
					fortschrittImFeld = false;
					continue;
				}
				feldVerlassen(mc);
				continue;
			}
			int erste = sorten.get(sorteNr);
			if (!leer.contains(erste) && fehlenHier(mc, erste) > 0) {
				break;
			}
			sorteNr++;
		}
		// bis zu 4 Sorten zusammen bauen (so viele, wie Hotbar-Plätze frei sind: Slot 6, 3, 4, 7)
		List<Integer> slots = bauSlots(p);
		List<Integer> neu = new ArrayList<>();
		int k = sorteNr;
		while (k < sorten.size() && neu.size() < slots.size()) {
			int j = sorten.get(k++);
			if (!leer.contains(j) && fehlenHier(mc, j) > 0) {
				neu.add(j);
			}
		}
		gruppeEnde = k;
		// erst alles holen, was fehlt (je Sorte nur einmal)
		for (int j : neu) {
			Item it = plan.zustaende[j].getBlock().asItem();
			if (!geholt.contains(j) && FunkTerminal.anzahl(p, it) < Math.min(fehlenHier(mc, j), 64)) {
				index = j;
				item = it;
				holen(mc, p);
				return;
			}
		}
		if (!geruestErde(mc, p)) {
			return; // erst Erde fürs Gerüst holen
		}
		neu.removeIf(j -> FunkTerminal.anzahl(p, plan.zustaende[j].getBlock().asItem()) == 0); // auch nach dem Holen nichts da
		if (neu.isEmpty()) { // diese Sorten erst mal lassen
			sorteNr = gruppeEnde;
			geholt.clear();
			return;
		}
		bauGruppe = neu;
		index = bauGruppe.get(0);
		item = plan.zustaende[index].getBlock().asItem();
		// erst wenn die Blöcke wirklich in ihren Hotbar-Plätzen liegen, Baritone starten (sonst "Missing materials" und er hängt)
		if (!gruppeImSlot(mc, p, slots) && slotWarte < 60) {
			slotWarte++;
			return;
		}
		if (slotWarte >= 60) {
			// was nicht in die Hotbar kam, diesmal weglassen (sonst fehlt Baritone das Material und er hängt)
			List<Integer> drin = new ArrayList<>();
			for (int n = 0; n < bauGruppe.size(); n++) {
				if (gruppeSlot[n] >= 0 && p.getInventory().getItem(gruppeSlot[n]).is(gruppeItem(n))) {
					drin.add(bauGruppe.get(n));
				}
			}
			System.out.println("[Tittow Panel] Bauen: " + gruppeNamen() + " kam nicht ganz in die Hotbar, baut nur mit "
					+ drin.size() + " Sorte(n)");
			if (!drin.isEmpty()) {
				bauGruppe = drin;
				index = bauGruppe.get(0);
				item = plan.zustaende[index].getBlock().asItem();
				gruppeImSlot(mc, p, slots);
			}
		}
		int rest = rest(mc);
		slotWarte = 0;
		geholt.clear();
		lagerLeer.clear();
		if (!passStarten()) {
			stoppen(mc, "Baritone hat den Bauplan nicht angenommen.");
			return;
		}
		baut = true;
		ausweichVersuche = 0; // neue Sorte: beim nächsten Hängen darf er wieder erst ausweichen
		aufpassTicks = 0;
		stillstand = 0;
		letzterRest = rest;
		passStartRest = rest;
		letztePos = p.position();
		anker = p.position();
		warte = 40; // Baritone braucht einen Moment
		if (!schichtAngesagt) {
			schichtAngesagt = true;
			chat(p, turm >= 0
					? turmName(turm) + " von " + turmFelder.size() + ", Höhe " + y + " (Y " + (tor.getY() + y) + ")."
					: "Höhe " + y + " (Y " + (tor.getY() + y) + "): " + schichtSorten.size() + " Blocksorte(n), in "
							+ felder.size() + " Feldern.");
		}
	}

	/** Nächste Höhe (oder oben angekommen: Übersprungenes nachholen bzw. Abschnitt fertig). */
	private void naechsteSchicht(Minecraft mc, LocalPlayer p) {
		vorFeldVergessen();
		runde = 0;
		fortschrittInRunde = false;
		feld = null;
		feldNr = 0;
		schichtAngesagt = false;
		if (teilBau) { // nächste Höhe, die noch nicht steht: erst die Mauer, dann Turm für Turm
			if (!naechsteOffeneStelle(mc, p)) {
				y = bis + 1;
			}
			feldNr = feldAnfang();
		} else {
			y++;
		}
		einstellungen.burgBauSchicht = y; // merken, wo er gerade ist
		einstellungen.speichern();
		if (y > bis) {
			// oben angekommen: was übersprungen wurde, jetzt nachholen (bis zu 3 Durchgänge von unten nach oben)
			long offenGesamt = offenGesamt(mc);
			if (offenGesamt > 0 && nachholRunde < 3) {
				nachholRunde++;
				chat(p, "Jetzt macht er fertig, was er übersprungen hat (" + offenGesamt + " Blöcke, Durchgang " + nachholRunde + " von 3).");
				if (teilBau) {
					vonVorn(mc, p);
				} else {
					y = von;
				}
				feldNr = feldAnfang();
				schichtSorten = sortenDerSchicht(y);
				restAblegen(mc);
				return;
			}
			if (offenGesamt > 0 && offenGesamt <= REST_BIS && teil == INNEN && !restGemacht) {
				restStarten(mc, p); // die letzten Blöcke einzeln und direkt setzen
				return;
			}
			if (offenGesamt > 0 && teilBau) {
				restStellenMelden(mc, p);
			}
			if (offenGesamt > 0 && !leer.isEmpty()) {
				StringBuilder namen = new StringBuilder();
				for (int i : leer) {
					namen.append(namen.length() > 0 ? ", " : "").append(new ItemStack(plan.zustaende[i].getBlock().asItem()).getHoverName().getString());
				}
				chat(p, "§c" + offenGesamt + " Blöcke fehlen noch.§r Im Funk-Terminal war alle: " + namen
						+ ". Besorg mehr und klick " + weiterKnopf() + ".");
			} else if (offenGesamt > 0) {
				chat(p, "§c" + offenGesamt + " Blöcke gehen auch nach 3 Nachhol-Durchgängen nicht§r – die bitte selbst setzen.");
			}
			if (teil == INNEN) { // Innengebäude: kein Runtersteigen über Erde und kein Aufräumen mehr
				abschnittFertig(mc);
				return;
			}
			if (teilBau) { // steht er noch oben auf einem Turm: erst runter
				turm = -1;
				abstiegWennNoetig(p, abstiegBis());
				if (abstieg) {
					aufraeumenNachAbstieg = true;
					return;
				}
			}
			aufraeumenStarten(mc, p); // erst das Erd-Gerüst wieder weg, dann ist der Abschnitt fertig
			return;
		}
		schichtSorten = sortenDerSchicht(y);
		restAblegen(mc);
		hochNachSchicht = true; // Höhe fertig: gleich schauen, ob er sich mit einem Sprung auf die neue Höhe setzen kann
		hochHolWarte = 0;
		hochGeholt = false;
	}

	// ---- Mauer mit Türmen bzw. Innengebäude: unten in Feldern rundherum, oben jeder hohe Teil einzeln ------------------

	/**
	 * Die Felder, in denen unten (bis unter turmAb) etwas hingehört. Die letzte Reihe liegt am Rand, so passt jeder Turm
	 * hinein. Mauer: einmal im Kreis herum. Innen: von außen nach innen (erst die Hallen, dann die Kirche).
	 */
	private List<int[]> ringFelderMachen() {
		List<Integer> xs = feldGrenzen(plan.w), zs = feldGrenzen(plan.l);
		// innen zwei Gruppen nacheinander: erst die Hallen an der Mauer, dann die Kirche (jedes Feld trägt die Gruppe an Stelle 4)
		int gruppenZahl = teil == INNEN ? 2 : 1;
		int[] start = new int[gruppenZahl + 1];
		List<int[]> alle = new ArrayList<>();
		double cx = (plan.w - 1) / 2.0, cz = (plan.l - 1) / 2.0;
		for (int g = 0; g < gruppenZahl; g++) {
			start[g] = alle.size();
			List<int[]> f = new ArrayList<>();
			for (int zi = 0; zi < zs.size() - 1; zi++) {
				for (int xi = 0; xi < xs.size() - 1; xi++) {
					int[] k = teil == INNEN ? new int[] { xs.get(xi), zs.get(zi), xs.get(xi + 1) - 1, zs.get(zi + 1) - 1, g }
							: new int[] { xs.get(xi), zs.get(zi), xs.get(xi + 1) - 1, zs.get(zi + 1) - 1 };
					for (int yy = von; yy <= Math.min(bis, turmAb - 1); yy++) {
						if (feldZaehlen(null, yy, k) > 0) {
							f.add(k);
							break;
						}
					}
				}
			}
			// einmal im Kreis herum: das nächste Feld liegt immer neben dem letzten, er läuft oben auf dem Gebauten weiter
			f.sort((a, b) -> Double.compare(Math.atan2((a[1] + a[3]) / 2.0 - cz, (a[0] + a[2]) / 2.0 - cx),
					Math.atan2((b[1] + b[3]) / 2.0 - cz, (b[0] + b[2]) / 2.0 - cx)));
			alle.addAll(f);
		}
		start[gruppenZahl] = alle.size();
		gruppenStart = teil == INNEN ? start : null;
		return alle;
	}

	/** Innen: Gehört die Stelle x, z zur Gruppe des Felds f (Hallen oder Kirche)? Felder ohne Gruppe: immer. */
	private static boolean imFeld(int[] f, int x, int z) {
		return f == null || f.length < 5 || (Bauplan.innenHalle(x, z) ? 0 : 1) == f[4];
	}

	private int gruppen() {
		return gruppenStart == null ? 1 : gruppenStart.length - 1;
	}

	private int gruppeAnfang(int g) {
		return gruppenStart == null ? 0 : gruppenStart[g];
	}

	private int gruppeEnde(int g) {
		return gruppenStart == null ? ringFelder.size() : gruppenStart[g + 1];
	}

	/** Für den Chat: welche Gruppe innen gerade dran ist. */
	private static String gruppeName(int g) {
		return g == 0 ? "die Hallen an der Mauer" : "die Kirche mit Fassadentürmen (bis Höhe " + (INNEN_TURM_AB - 1) + ")";
	}

	/** Wie die hohen Teile im Chat heißen: bei der Mauer "Turm 3", innen z. B. "Teil 2 (Kirche mit Mittelturm)". */
	private String turmName(int t) {
		if (teil != INNEN) {
			return "Turm " + (t + 1);
		}
		int[] k = turmFelder.get(t);
		boolean groesster = true;
		for (int[] o : turmFelder) {
			if ((o[2] - o[0] + 1) * (o[3] - o[1] + 1) > (k[2] - k[0] + 1) * (k[3] - k[1] + 1)) {
				groesster = false;
			}
		}
		return "Teil " + (t + 1) + " (" + (groesster ? "Kirche mit Mittelturm" : "Fassadenturm") + ")";
	}

	/** Bis auf diese Höhe (Füße) steigt er nach einem hohen Teil wieder runter: Mauer oben, innen auf Höhe turmAb. */
	private int abstiegBis() {
		return teil == MAUER ? ABSTIEG_BIS : turmAb;
	}

	/** Für den Chat: "den Sockel", "die Mauer mit Türmen" oder "die Innengebäude". */
	private String teilWen() {
		return teil == INNEN ? "die Innengebäude" : teilBau ? "die Mauer mit Türmen" : "den Sockel";
	}

	private static List<Integer> feldGrenzen(int n) {
		List<Integer> g = new ArrayList<>();
		for (int v = 0; v < n - FELD; v += FELD) {
			g.add(v);
		}
		g.add(n - FELD);
		g.add(n);
		return g;
	}

	/** Wie viele Mauer-Blöcke in Höhe yy im Feld f noch fehlen. mc = null: wie viele dort laut Plan hingehören. */
	private int feldZaehlen(Minecraft mc, int yy, int[] f) {
		int n = 0;
		for (int z = f[1]; z <= f[3]; z++) {
			for (int x = f[0]; x <= f[2]; x++) {
				int i = plan.index(x, yy, z);
				if (!plan.setzbar(i) || !gehoert(x, z) || !imFeld(f, x, z)) {
					continue;
				}
				if (mc == null) {
					n++;
					continue;
				}
				int[] w = Burgvorschau.welt(tor, vorne, x + Bauplan.VERSATZ, z + Bauplan.VERSATZ);
				if (!stehtSchon(mc, plan, tor, x, yy, z, w, i, teil == MAUER)) {
					n++;
				}
			}
		}
		return n;
	}

	private boolean feldGeladen(Minecraft mc, int[] f) {
		for (int[] e : new int[][] { { f[0], f[1] }, { f[2], f[1] }, { f[0], f[3] }, { f[2], f[3] } }) {
			int[] w = Burgvorschau.welt(tor, vorne, e[0] + Bauplan.VERSATZ, e[1] + Bauplan.VERSATZ);
			if (!mc.level.hasChunk(w[0] >> 4, w[1] >> 4)) {
				return false;
			}
		}
		return true;
	}

	/** Was im Feld noch fehlt. Was gerade nicht geladen ist, zählt mit dem zuletzt gesehenen Stand. */
	private int feldRest(Minecraft mc, int yy, int nr) {
		feldOffen[yy - von][nr] = feldZaehlen(mc, yy, felderFuer(yy).get(nr));
		return feldOffen[yy - von][nr];
	}

	/** Bis Höhe 19 wird in Feldern rundherum gebaut, darüber gilt jeder Turm als ein Feld. */
	private List<int[]> felderFuer(int yy) {
		return yy >= turmAb ? turmFelder : ringFelder;
	}

	private int feldAnfang() {
		return turm >= 0 ? turm : teilBau ? gruppeAnfang(gruppe) : 0;
	}

	private int feldEnde() {
		return turm >= 0 ? turm + 1 : teilBau ? gruppeEnde(gruppe) : felder.size();
	}

	/** Fängt unten an: sucht die erste Stelle, an der noch etwas fehlt. */
	private void vonVorn(Minecraft mc, LocalPlayer p) {
		vorFeldVergessen();
		turm = -1;
		gruppe = 0;
		y = von - 1;
		if (naechsteOffeneStelle(mc, p)) {
			if (turm < 0) {
				abstiegWennNoetig(p, teil == MAUER ? Math.max(ABSTIEG_BIS, y + 2) : y + 2); // innen: ganz runter zur offenen Stelle
			}
			return;
		}
		// alles steht: über die oberste Mauer-Höhe läuft er direkt ins Nachsehen und Aufräumen
		turm = -1;
		y = Math.min(bis, turmAb - 1);
		felder = ringFelder;
	}

	/**
	 * Geht von der aktuellen Stelle zur nächsten, an der etwas fehlt: an der Mauer die nächste Höhe, am Turm die nächste
	 * Höhe desselben Turms. Ist er fertig, kommt der nächste Turm dran. false = alles steht.
	 */
	private boolean naechsteOffeneStelle(Minecraft mc, LocalPlayer p) {
		if (turm < 0) { // innen: erst die Hallen ganz (bis unter turmAb), dann die Kirche, jede Höhe einmal im Kreis
			for (int g = gruppe; g < gruppen(); g++) {
				for (int yy = g == gruppe ? Math.max(von, y + 1) : von; yy < turmAb && yy <= bis; yy++) {
					for (int nr = gruppeAnfang(g); nr < gruppeEnde(g); nr++) {
						if (feldRest(mc, yy, nr) > 0) {
							felder = ringFelder;
							y = yy;
							if (g != gruppe) {
								gruppe = g;
								chat(p, "§eJetzt " + gruppeName(g) + ":§r Höhe für Höhe einmal im Kreis herum.");
								abstiegWennNoetig(p, yy + 2); // steht er noch oben auf den Hallen: erst runter
							}
							return true;
						}
					}
				}
			}
		} else {
			for (int yy = Math.max(turmAb, y + 1); yy <= bis; yy++) {
				if (feldRest(mc, yy, turm) > 0) {
					y = yy;
					return true;
				}
			}
		}
		int t = naechsterOffenerTurm(mc, p);
		if (t < 0) {
			return false;
		}
		turm = t;
		felder = turmFelder;
		for (int yy = turmAb; yy <= bis; yy++) {
			if (feldRest(mc, yy, t) > 0) {
				y = yy;
				break;
			}
		}
		chat(p, "§eJetzt " + turmName(t) + " von " + turmFelder.size() + ":§r Er baut ihn ganz fertig und steigt dabei mit hoch.");
		abstiegWennNoetig(p, abstiegBis());
		return true;
	}

	/** Der nächste Turm, an dem noch etwas fehlt: nach einem Turm der Nachbar im Kreis, sonst der nächstgelegene. -1 = keiner. */
	private int naechsterOffenerTurm(Minecraft mc, LocalPlayer p) {
		int n = turmFelder.size();
		if (turm >= 0) {
			for (int k = 1; k < n; k++) {
				int t = (turm + k) % n;
				if (turmOffen(mc, t)) {
					return t;
				}
			}
			return -1;
		}
		int[] m = Burgvorschau.plan(tor, vorne, p.getBlockX(), p.getBlockZ());
		int px = m[0] - Bauplan.VERSATZ, pz = m[1] - Bauplan.VERSATZ, beste = -1;
		double besteWeite = Double.MAX_VALUE;
		for (int t = 0; t < n; t++) {
			int[] k = turmFelder.get(t);
			double weite = Math.hypot((k[0] + k[2]) / 2.0 - px, (k[1] + k[3]) / 2.0 - pz);
			if (weite < besteWeite && turmOffen(mc, t)) {
				beste = t;
				besteWeite = weite;
			}
		}
		return beste;
	}

	private boolean turmOffen(Minecraft mc, int t) {
		for (int yy = turmAb; yy <= bis; yy++) {
			if (feldRest(mc, yy, t) > 0) {
				return true;
			}
		}
		return false;
	}

	// ---- Vom Turm wieder runter: Erd-Treppe -----------------------------------------------------

	private static boolean imKasten(int[] k, int px, int pz) {
		return px >= k[0] && px <= k[2] && pz >= k[1] && pz <= k[3];
	}

	/** Steht er höher als "grenze" und nicht auf dem Turm, der jetzt dran ist? Dann steigt er erst runter. */
	private void abstiegWennNoetig(LocalPlayer p, int grenze) {
		if (!teilBau || abstieg || sprung > 0 || p.getBlockY() - tor.getY() <= grenze) {
			return;
		}
		int[] m = Burgvorschau.plan(tor, vorne, p.getBlockX(), p.getBlockZ());
		int px = m[0] - Bauplan.VERSATZ, pz = m[1] - Bauplan.VERSATZ;
		if (turm >= 0 && imKasten(turmFelder.get(turm), px, pz)) {
			return;
		}
		abstiegVon = null;
		for (int[] k : turmFelder) {
			if (imKasten(k, px, pz)) {
				abstiegVon = k;
				break;
			}
		}
		abstiegZiel = teil == MAUER ? ABSTIEG_BIS : grenze; // bis hierhin geht die Erd-Treppe runter
		BaritoneRahmen.befehl("stop");
		sprungZiel = landeplatz(Minecraft.getInstance());
		if (sprungZiel != null) { // vom Turm einfach auf die Mauer runterspringen
			sprung = 1;
			sprungTicks = 0;
			chat(p, "Turm fertig: Er springt runter auf die Mauer.");
			return;
		}
		treppeStarten(p);
	}

	/** Notlösung, wenn es keinen Landeplatz gibt oder zu wenig Leben da ist: über eine Erd-Treppe runter. */
	private void treppeStarten(LocalPlayer p) {
		abstieg = true;
		abstiegGeht = null;
		abstiegTicks = 0;
		abstiegFehler = 0;
		abstiegSetzt = 0;
		BaritoneRahmen.befehl("stop");
		chat(p, "Er steigt über eine Erd-Treppe runter" + (teil == MAUER ? " auf die Mauer (die Treppe baut er am Ende wieder ab)." : "."));
	}

	/**
	 * Ein Platz oben auf der fertigen Mauer direkt neben dem Turm, auf den er springen kann. Am liebsten der, der am
	 * nächsten am Ziel liegt (nächster Turm bzw. Burgmitte). null = keiner (dann die Erd-Treppe).
	 */
	private BlockPos landeplatz(Minecraft mc) {
		if (teil != MAUER || abstiegVon == null || mc.level == null) { // innen gibt es keine Mauer zum Draufspringen
			return null;
		}
		int[] k = abstiegVon;
		int[] ziel = turm >= 0 ? turmFelder.get(turm) : new int[] { plan.w / 2, plan.l / 2, plan.w / 2, plan.l / 2 };
		double zx = (ziel[0] + ziel[2]) / 2.0, zz = (ziel[1] + ziel[3]) / 2.0;
		BlockPos beste = null;
		double besteWeite = Double.MAX_VALUE;
		for (int z = k[1] - 3; z <= k[3] + 3; z++) {
			for (int x = k[0] - 3; x <= k[2] + 3; x++) {
				if (imKasten(k, x, z) || x < 0 || z < 0 || x >= plan.w || z >= plan.l || !Bauplan.mauerRing(x, z)) {
					continue;
				}
				int oben = -1; // die oberste Mauer-Höhe an dieser Stelle (unter den Türmen)
				for (int yy = turmAb - 1; yy >= von; yy--) {
					if (plan.setzbar(plan.index(x, yy, z))) {
						oben = yy;
						break;
					}
				}
				if (oben < 0) {
					continue;
				}
				int[] w = Burgvorschau.welt(tor, vorne, x + Bauplan.VERSATZ, z + Bauplan.VERSATZ);
				BlockPos fuss = new BlockPos(w[0], tor.getY() + oben + 1, w[1]);
				if (frei(mc, fuss.below()) || !frei(mc, fuss) || !frei(mc, fuss.above())) {
					continue; // Mauer dort noch nicht fertig, oder kein Platz zum Landen
				}
				double weite = Math.hypot(x - zx, z - zz);
				if (weite < besteWeite) {
					beste = fuss;
					besteWeite = weite;
				}
			}
		}
		return beste;
	}

	/** Sprung vom Turm: erst genug Leben, dann darf Baritone tief fallen und springt auf den Landeplatz. */
	private void springen(Minecraft mc, LocalPlayer p) {
		sprungTicks++;
		if (sprung == 1) {
			if (p.getHealth() >= SPRUNG_LEBEN) {
				if (altFallHoehe == null) {
					altFallHoehe = BaritoneRahmen.einstellungLesen("maxFallHeightNoWater");
				}
				BaritoneRahmen.einstellung("maxFallHeightNoWater", SPRUNG_TIEFE);
				BaritoneRahmen.befehl("goto " + sprungZiel.getX() + " " + sprungZiel.getY() + " " + sprungZiel.getZ());
				sprung = 2;
				sprungTicks = 0;
			} else if (sprungTicks == 1) {
				chat(p, "Er wartet oben, bis er wieder 9 Herzen hat, dann springt er.");
			} else if (sprungTicks > 20 * 120) {
				sprungEnde(mc, p, false, "Nach 2 Minuten noch zu wenig Leben zum Springen.");
			}
			return;
		}
		boolean unten = p.onGround() && p.getBlockY() - tor.getY() <= ABSTIEG_BIS + 1;
		if (unten || p.onGround() && p.blockPosition().distManhattan(sprungZiel) <= 1) {
			sprungEnde(mc, p, true, null);
		} else if (sprungTicks > 20 * 40) {
			sprungEnde(mc, p, false, "Er findet keinen Weg zum Absprung.");
		}
	}

	private void sprungEnde(Minecraft mc, LocalPlayer p, boolean geschafft, String grund) {
		BaritoneRahmen.befehl("stop");
		fallHoeheZurueck();
		sprung = 0;
		warte = 10;
		if (!geschafft) {
			chat(p, "§e" + grund + "§r Er nimmt die Erd-Treppe.");
			treppeStarten(p); // macht nach der Treppe auch mit dem Aufräumen weiter, falls das dran war
			return;
		}
		if (aufraeumenNachAbstieg) {
			aufraeumenNachAbstieg = false;
			aufraeumenStarten(mc, p);
		}
	}

	private void fallHoeheZurueck() {
		if (altFallHoehe != null) {
			BaritoneRahmen.einstellung("maxFallHeightNoWater", altFallHoehe);
			altFallHoehe = null;
		}
	}

	/** Eine Stufe nach der anderen: Erde schräg unter den nächsten Schritt setzen, draufgehen, wieder von vorn. */
	private void absteigen(Minecraft mc, LocalPlayer p) {
		abstiegTicks++;
		if (abstiegGeht != null) {
			if (p.onGround() && p.blockPosition().equals(abstiegGeht)) {
				BaritoneRahmen.befehl("stop");
				abstiegGeht = null;
				abstiegTicks = 0;
				abstiegFehler = 0;
				abstiegSetzt = 0;
				warte = 2;
			} else if (abstiegTicks > 100) {
				BaritoneRahmen.befehl("stop");
				abstiegGeht = null;
				abstiegTicks = 0;
				if (++abstiegFehler >= 3) {
					abstiegEnde(mc, p, false);
				}
			}
			return;
		}
		if (!p.onGround()) {
			if (abstiegTicks > 100) {
				abstiegEnde(mc, p, false);
			}
			return;
		}
		BlockPos f = p.blockPosition();
		if (f.getY() - tor.getY() <= abstiegZiel) {
			abstiegEnde(mc, p, true);
			return;
		}
		if (!geruestErde(mc, p)) {
			return; // holt gerade Erde aus dem Funk-Terminal
		}
		Direction d = abstiegRichtung(mc, f);
		if (d == null) {
			abstiegEnde(mc, p, false);
			return;
		}
		BlockPos neu = f.relative(d).below(), boden = neu.below(), stuetze = f.below(2);
		if (frei(mc, boden)) { // unter der neuen Stufe ist Luft: erst ein Stützblock unter ihm, dann die Stufe daran
			BlockPos setzen = frei(mc, stuetze) ? stuetze : boden;
			if (++abstiegSetzt > 8 || !erdeSetzen(mc, p, setzen)) {
				abstiegEnde(mc, p, false);
				return;
			}
			warte = 3;
			return;
		}
		abstiegGeht = neu;
		abstiegTicks = 0;
		BaritoneRahmen.befehl("goto " + neu.getX() + " " + neu.getY() + " " + neu.getZ());
	}

	private void abstiegEnde(Minecraft mc, LocalPlayer p, boolean geschafft) {
		abstieg = false;
		abstiegGeht = null;
		BaritoneRahmen.befehl("stop");
		warte = 5;
		if (!geschafft) {
			System.out.println("[Tittow Panel] Erd-Treppe: kommt bei " + p.blockPosition().toShortString() + " nicht weiter runter");
			chat(p, "§eDie Erd-Treppe geht hier nicht weiter§r (" + p.blockPosition().toShortString() + "). Er versucht es auf normalem Weg.");
		}
		if (aufraeumenNachAbstieg) {
			aufraeumenNachAbstieg = false;
			aufraeumenStarten(mc, p);
		}
	}

	/** In welche Richtung die nächste Stufe geht: möglichst zum Ziel, aber nie zurück in den Turm hinein. */
	private Direction abstiegRichtung(Minecraft mc, BlockPos f) {
		int[] ziel = turm >= 0 ? turmFelder.get(turm) : new int[] { plan.w / 2, plan.l / 2, plan.w / 2, plan.l / 2 };
		int[] w = Burgvorschau.welt(tor, vorne, Bauplan.VERSATZ + (ziel[0] + ziel[2]) / 2, Bauplan.VERSATZ + (ziel[1] + ziel[3]) / 2);
		List<Direction> richtungen = new ArrayList<>();
		for (Direction d : Direction.Plane.HORIZONTAL) {
			richtungen.add(d);
		}
		richtungen.sort((a, b) -> Double.compare(
				Math.hypot(f.getX() + a.getStepX() - w[0], f.getZ() + a.getStepZ() - w[1]),
				Math.hypot(f.getX() + b.getStepX() - w[0], f.getZ() + b.getStepZ() - w[1])));
		for (Direction d : richtungen) {
			BlockPos neu = f.relative(d).below();
			if (!frei(mc, neu) || !frei(mc, neu.above()) || !frei(mc, neu.above(2))
					|| kommtNochHin(mc, neu) || kommtNochHin(mc, neu.below())) {
				continue;
			}
			if (abstiegVon != null && turmAbstand(neu) < turmAbstand(f)) {
				continue; // nicht wieder ins Dach oder in den hohlen Turm
			}
			return d;
		}
		return null;
	}

	/** Gehört an diese freie Stelle noch ein Mauer-Block? Dann dort keine Treppe. */
	private boolean kommtNochHin(Minecraft mc, BlockPos pos) {
		int[] m = Burgvorschau.plan(tor, vorne, pos.getX(), pos.getZ());
		int px = m[0] - Bauplan.VERSATZ, pz = m[1] - Bauplan.VERSATZ;
		return px >= 0 && pz >= 0 && px < plan.w && pz < plan.l && gehoert(px, pz)
				&& plan.setzbar(plan.index(px, pos.getY() - tor.getY(), pz)) && frei(mc, pos);
	}

	/** Wie weit diese Stelle von der Mitte des Turms weg ist, von dem er runtersteigt. */
	private double turmAbstand(BlockPos pos) {
		int[] m = Burgvorschau.plan(tor, vorne, pos.getX(), pos.getZ());
		return Math.max(Math.abs(m[0] - Bauplan.VERSATZ - (abstiegVon[0] + abstiegVon[2]) / 2.0),
				Math.abs(m[1] - Bauplan.VERSATZ - (abstiegVon[1] + abstiegVon[3]) / 2.0));
	}

	/** Wie viele Blöcke im ganzen Bauabschnitt noch fehlen. */
	/** Beim Losbauen: wo an der Mauer noch Löcher sind (die Mauer bis Höhe 19 und jeder Turm einzeln). */
	private void lochUebersicht(LocalPlayer p) {
		long mauer = 0, alle = 0;
		long[] tuerme = new long[turmFelder.size()];
		for (int yy = von; yy <= bis; yy++) {
			for (int nr = 0; nr < feldOffen[yy - von].length; nr++) {
				int n = feldOffen[yy - von][nr];
				alle += n;
				if (yy < turmAb) {
					mauer += n;
				} else {
					tuerme[nr] += n;
				}
			}
		}
		if (alle == 0) {
			return;
		}
		StringBuilder b = new StringBuilder("§eNoch " + zahl(alle) + " Blöcke offen:§r ");
		boolean erst = true;
		if (mauer > 0) {
			b.append(teil == INNEN ? "Unten bis Höhe " : "Mauer bis Höhe ").append(turmAb - 1).append(": ").append(zahl(mauer));
			erst = false;
		}
		for (int t = 0; t < tuerme.length; t++) {
			if (tuerme[t] > 0) {
				b.append(erst ? "" : ", ").append(turmName(t)).append(": ").append(zahl(tuerme[t]));
				erst = false;
			}
		}
		chat(p, b.toString());
	}

	/** Was nach allen Durchgängen noch fehlt: die ersten Stellen mit Koordinaten, damit man sie selbst setzen kann. */
	private void restStellenMelden(Minecraft mc, LocalPlayer p) {
		final int zeigen = 12;
		int gefunden = 0;
		List<String> zeilen = new ArrayList<>();
		for (int yy = von; yy <= bis; yy++) {
			for (int z = 0; z < plan.l; z++) {
				for (int x = 0; x < plan.w; x++) {
					int i = plan.index(x, yy, z);
					if (!plan.setzbar(i) || !gehoert(x, z)) {
						continue;
					}
					int[] w = Burgvorschau.welt(tor, vorne, x + Bauplan.VERSATZ, z + Bauplan.VERSATZ);
					if (stehtSchon(mc, plan, tor, x, yy, z, w, i, teil == MAUER)) {
						continue;
					}
					if (++gefunden <= zeigen) {
						zeilen.add(" §7• " + w[0] + " " + (tor.getY() + yy) + " " + w[1] + "§r – "
								+ new ItemStack(plan.zustaende[i].getBlock().asItem()).getHoverName().getString());
					}
				}
			}
		}
		if (gefunden == 0) {
			return;
		}
		chat(p, "Hier fehlt noch etwas (X Y Z):");
		for (String z : zeilen) {
			p.sendSystemMessage(Component.literal(z));
		}
		if (gefunden > zeigen) {
			p.sendSystemMessage(Component.literal(" §7… und " + (gefunden - zeigen) + " weitere"));
		}
	}

	private long offenGesamt(Minecraft mc) {
		if (!teilBau || feldOffen == null) {
			return summe(nochZuBauen(mc));
		}
		long n = 0;
		for (int yy = von; yy <= bis; yy++) {
			int felderHier = felderFuer(yy).size();
			for (int nr = 0; nr < felderHier; nr++) {
				n += feldRest(mc, yy, nr);
			}
		}
		return n;
	}

	private void feldVerlassen(Minecraft mc) {
		if (teilBau) {
			int rest = feldRest(mc, y, feldNr);
			if (vorFeldNr >= 0 && vorFeldNr != feldNr) {
				feldRest(mc, y, vorFeldNr); // Stand vom mitgenommenen Feld auffrischen
			}
			// Reste dieses Feldes beim nächsten Feld gleich mitbauen (nur unten im Kreis, nicht an den Türmen)
			if (turm < 0 && rest > 0 && feld != null) {
				vorFeld = feld;
				vorFeldNr = feldNr;
			} else {
				vorFeldVergessen();
			}
		}
		feld = null;
		feldNr++;
	}

	// ---- Reste vom letzten Feld gleich im nächsten mitbauen -------------------------------------------

	private int[] vorFeld;       // das Feld davor, wenn dort noch etwas fehlt
	private int vorFeldNr = -1;

	private void vorFeldVergessen() {
		vorFeld = null;
		vorFeldNr = -1;
	}

	/**
	 * Das Feld davor, wenn es direkt neben dem aktuellen liegt (gleiche Gruppe) und dort noch etwas fehlt, sonst null.
	 * Am Feldrand fehlt oft der Nachbar zum Anbauen, der steht erst, wenn das nächste Feld gebaut ist: dann setzt er die
	 * Reste gleich mit, statt erst nach der ganzen Runde zurückzulaufen.
	 */
	private int[] mitFeld() {
		int[] v = vorFeld;
		if (v == null || feld == null || turm >= 0 || v == feld) {
			return null;
		}
		if (v.length >= 5 && feld.length >= 5 && v[4] != feld[4]) {
			return null;
		}
		boolean nah = v[0] <= feld[2] + 1 && v[2] >= feld[0] - 1 && v[1] <= feld[3] + 1 && v[3] >= feld[1] - 1;
		return nah ? v : null;
	}

	/** Wie viele Stellen der Sorte j im aktuellen Feld und in den Resten vom Feld davor noch fehlen. */
	private int fehlenHier(Minecraft mc, int j) {
		int[] v = mitFeld();
		return fehlen(mc, j, feld) + (v != null ? fehlen(mc, j, v) : 0);
	}

	private void zumFeldLaufen(int[] f) {
		int[] w = Burgvorschau.welt(tor, vorne, Bauplan.VERSATZ + (f[0] + f[2]) / 2, Bauplan.VERSATZ + (f[1] + f[3]) / 2);
		laufFeld = f;
		laufTicks = 0;
		BaritoneRahmen.befehl("goto " + w[0] + " " + w[1]);
	}

	/** Steht er außen an der Burg? Dann erst zur Innenseite des Felds gehen. true = er läuft jetzt los. */
	private boolean nachInnen(Minecraft mc, LocalPlayer p, int[] f) {
		int[] m = Burgvorschau.plan(tor, vorne, p.getBlockX(), p.getBlockZ());
		int px = m[0] - Bauplan.VERSATZ, pz = m[1] - Bauplan.VERSATZ;
		if (turm >= 0) { // am Turm: oben auf dem Rand bleiben, sonst baut er das Dach über sich zu
			if (p.getY() >= tor.getY() + y - 0.5) {
				return false;
			}
		} else if (px >= 2 && pz >= 2 && px < plan.w - 2 && pz < plan.l - 2) {
			return false; // steht schon auf der Mauer oder innen
		}
		BlockPos ziel = innenPlatz(mc, f);
		if (ziel == null || p.position().distanceTo(Vec3.atBottomCenterOf(ziel)) < 3) {
			return false;
		}
		innenZiel = ziel;
		innenTicks = 0;
		innenPos = p.position();
		BaritoneRahmen.befehl("goto " + ziel.getX() + " " + ziel.getY() + " " + ziel.getZ());
		return true;
	}

	/** Der freie Stehplatz im Feld, der am nächsten an der Burgmitte liegt (auf dem Boden oder oben auf der Mauer). */
	private BlockPos innenPlatz(Minecraft mc, int[] f) {
		double cx = (plan.w - 1) / 2.0, cz = (plan.l - 1) / 2.0;
		for (int yy = y; yy <= y + 1; yy++) {
			BlockPos beste = null;
			double besteWeite = Double.MAX_VALUE;
			for (int z = f[1]; z <= f[3]; z++) {
				for (int x = f[0]; x <= f[2]; x++) {
					double weite = Math.max(Math.abs(x - cx), Math.abs(z - cz));
					if (weite >= besteWeite) {
						continue;
					}
					int[] w = Burgvorschau.welt(tor, vorne, x + Bauplan.VERSATZ, z + Bauplan.VERSATZ);
					BlockPos fuss = new BlockPos(w[0], tor.getY() + yy, w[1]);
					if (frei(mc, fuss) && frei(mc, fuss.above()) && !frei(mc, fuss.below())) {
						beste = fuss;
						besteWeite = weite;
					}
				}
			}
			if (beste != null) {
				return beste;
			}
		}
		return null;
	}

	private static boolean frei(Minecraft mc, BlockPos b) {
		return mc.level.getBlockState(b).getCollisionShape(mc.level, b).isEmpty() && mc.level.getFluidState(b).isEmpty();
	}

	/** Die Sorten der Höhe yy, bei der Mauer nur die, die in der Mauer vorkommen. */
	private List<Integer> sortenDerSchicht(int yy) {
		List<Integer> alle = plan.sortenInSchicht(yy);
		if (!teilBau) {
			return alle;
		}
		boolean[] drin = new boolean[plan.ids.length];
		for (int z = 0; z < plan.l; z++) {
			for (int x = 0; x < plan.w; x++) {
				if (gehoert(x, z)) {
					drin[plan.index(x, yy, z)] = true;
				}
			}
		}
		List<Integer> r = new ArrayList<>();
		for (int i : alle) {
			if (drin[i]) {
				r.add(i);
			}
		}
		return r;
	}

	/** Merkt sich die Stellen bis 5 Blöcke neben der Mauer: nur dort kann Gerüst-Erde von ihm stehen. */
	private void mauerNahMachen() {
		mauerNah = new boolean[plan.w * plan.l];
		for (int z = 0; z < plan.l; z++) {
			for (int x = 0; x < plan.w; x++) {
				boolean nah = false;
				for (int dz = -5; dz <= 5 && !nah; dz += 5) {
					for (int dx = -5; dx <= 5 && !nah; dx += 5) {
						int xx = x + dx, zz = z + dz;
						nah = xx >= 0 && zz >= 0 && xx < plan.w && zz < plan.l && gehoert(xx, zz);
					}
				}
				mauerNah[z * plan.w + x] = nah;
			}
		}
	}

	/** Am Ende einer Höhe: übriges Baumaterial zurück ins Funk-Terminal (die Gerüst-Erde bleibt). */
	private void restAblegen(Minecraft mc) {
		zweck = Zweck.ABLEGEN;
		terminal.ablegen(mc, behalten(null));
	}

	/**
	 * Die Schicht in Felder von 16 x 16 teilen, Reihenfolge von außen nach innen (Ring für Ring, jeder Ring einmal
	 * herum). Außen steht schon die Mauer, so hat jeder neue Block meist schon einen Nachbarn, an den er ihn setzen kann.
	 */
	private List<int[]> felderMachen() {
		List<int[]> f = new ArrayList<>();
		for (int z0 = 0; z0 < plan.l; z0 += FELD) {
			for (int x0 = 0; x0 < plan.w; x0 += FELD) {
				f.add(new int[] { x0, z0, Math.min(x0 + FELD, plan.w) - 1, Math.min(z0 + FELD, plan.l) - 1 });
			}
		}
		vonAussenNachInnen(f);
		return f;
	}

	/** Sortiert Felder von außen nach innen: Ring für Ring, jeder Ring einmal herum. */
	private void vonAussenNachInnen(List<int[]> f) {
		double cx = (plan.w - 1) / 2.0, cz = (plan.l - 1) / 2.0;
		f.sort((a, b) -> {
			double ax = (a[0] + a[2]) / 2.0 - cx, az = (a[1] + a[3]) / 2.0 - cz;
			double bx = (b[0] + b[2]) / 2.0 - cx, bz = (b[1] + b[3]) / 2.0 - cz;
			int ring = Double.compare(Math.max(Math.abs(bx), Math.abs(bz)), Math.max(Math.abs(ax), Math.abs(az)));
			return ring != 0 ? ring : Double.compare(Math.atan2(az, ax), Math.atan2(bz, bx));
		});
	}

	/**
	 * Welche Sorten im aktuellen Feld (in dieser Höhe) noch nicht stimmen, in der Reihenfolge der Schicht. Die Reste vom
	 * Feld davor zählen mit (siehe mitFeld).
	 */
	private List<Integer> sortenImFeld(Minecraft mc) {
		boolean[] fehlt = new boolean[plan.ids.length];
		int[] v = mitFeld();
		for (int[] f : v != null ? new int[][] { feld, v } : new int[][] { feld }) {
			for (int z = f[1]; z <= f[3]; z++) {
				for (int x = f[0]; x <= f[2]; x++) {
					int i = plan.index(x, y, z);
					if (!fehlt[i] && plan.setzbar(i) && gehoert(x, z) && imFeld(f, x, z) && !stimmt(mc, x, z, i)) {
						fehlt[i] = true;
					}
				}
			}
		}
		List<Integer> r = new ArrayList<>();
		for (int i : schichtSorten) {
			if (fehlt[i]) {
				r.add(i);
			}
		}
		return r;
	}

	/** Steht an der Bauplan-Stelle x, z (aktuelle Höhe) schon der richtige Block? */
	private boolean stimmt(Minecraft mc, int x, int z, int i) {
		int[] w = Burgvorschau.welt(tor, vorne, x + Bauplan.VERSATZ, z + Bauplan.VERSATZ);
		return mc.level.hasChunk(w[0] >> 4, w[1] >> 4)
				&& mc.level.getBlockState(new BlockPos(w[0], tor.getY() + y, w[1])).is(plan.zustaende[i].getBlock());
	}

	// ---- Erde fürs Gerüst (Hochbauen) ----------------------------------------------------------

	/**
	 * Hält Slot 2 voll mit Erde, damit Baritone sich damit hochbauen kann. Was dort lag (die goldenen Karotten), kommt
	 * nach oben ins Inventar; zum Essen holt die Versorgung sie kurz wieder. false = holt gerade Erde aus dem Terminal.
	 */
	private boolean geruestErde(Minecraft mc, LocalPlayer p) {
		Inventory inv = p.getInventory();
		ItemStack in5 = inv.getItem(GERUEST_SLOT);
		if (in5.is(Items.GOLDEN_CARROT) && p.getFoodData().getFoodLevel() < 18) {
			return true; // er will gleich essen: die Karotten erst mal in Slot 2 lassen
		}
		if (in5.is(Items.DIRT) && in5.getCount() >= 16) {
			return true;
		}
		if (werkzeugIn5 == null && !in5.isEmpty() && !(in5.getItem() instanceof net.minecraft.world.item.BlockItem)) {
			werkzeugIn5 = in5.getItem(); // ein Werkzeug: merken, damit es am Ende zurück nach Slot 5 kommt
		}
		int beste = -1;
		for (int i = Inventory.getSelectionSize(); i < 36; i++) {
			ItemStack s = inv.getItem(i);
			if (s.is(Items.DIRT) && (beste < 0 || s.getCount() > inv.getItem(beste).getCount())) {
				beste = i;
			}
		}
		if (beste < 0 || in5.is(Items.DIRT) && inv.getItem(beste).getCount() <= in5.getCount()) {
			if (!erdeGeholt) { // keine Erde oben im Inventar: welche aus dem Funk-Terminal holen
				erdeGeholt = true;
				zweck = Zweck.HOLEN_ERDE;
				terminal.holen(mc, Items.DIRT, 128);
				return false;
			}
			return true; // keine Erde mehr da: dann eben ohne Gerüst
		}
		if (mc.gui.screen() != null || p.containerMenu != p.inventoryMenu || mc.gameMode == null) {
			return true;
		}
		mc.gameMode.handleContainerInput(p.inventoryMenu.containerId, beste, GERUEST_SLOT, ContainerInput.SWAP, p);
		erdeGeholt = false;
		return true;
	}

	/** Die Axt (oder was in Slot 5 lag) wieder zurück nach Slot 5. */
	private void werkzeugZurueck(Minecraft mc, LocalPlayer p) {
		if (p != null && !p.isAlive()) {
			werkzeugIn5 = null; // gestorben: die Sachen liegen am Boden, nichts tauschen
			return;
		}
		if (werkzeugIn5 == null || p == null || mc.gameMode == null) {
			return;
		}
		Inventory inv = p.getInventory();
		if (!inv.getItem(GERUEST_SLOT).is(werkzeugIn5)) {
			for (int i = Inventory.getSelectionSize(); i < 36; i++) {
				if (inv.getItem(i).is(werkzeugIn5)) {
					if (p.containerMenu != p.inventoryMenu) {
						p.closeContainer();
					}
					mc.gameMode.handleContainerInput(p.inventoryMenu.containerId, i, GERUEST_SLOT, ContainerInput.SWAP, p);
					break;
				}
			}
		}
		werkzeugIn5 = null;
	}

	// ---- Innengebäude: die letzten Blöcke einzeln setzen --------------------------------------------

	/** Fehlen höchstens so viele Blöcke, setzt er sie einzeln, statt nochmal alle Höhen durchzugehen. */
	private static final int REST_BIS = 300;
	/** Aus dieser Entfernung (Augen bis Nachbarblock) setzt er einen Block. */
	private static final double REST_REICHWEITE = 4.3;
	private boolean nurRest, restGemacht;
	private int restPhase;                  // 0 = nächsten Block suchen, 1 = geht hin, 2 = hat gesetzt und schaut nach
	private int restRunde, restAnfang, restTicks, restPlatzNr, restErde;
	private BlockPos restZiel;
	private int restSorte;
	private Vec3 restPos;                   // wo er beim Hingehen zuletzt stand (geht es voran?)
	private List<BlockPos> restPlaetze = List.of();
	private final java.util.Set<BlockPos> restDurch = new java.util.HashSet<>();         // in dieser Runde schon versucht
	private final java.util.Set<BlockPos> restUnerreichbar = new java.util.HashSet<>();  // dort kam er nicht hin
	private final java.util.Set<BlockPos> restSchlecht = new java.util.HashSet<>();      // von dort ging dieser eine Block nicht

	/** Steht hier wirklich die Burg? Mindestens die Hälfte der geladenen Sockel-Blöcke muss stimmen. */
	private boolean sockelSteht(Minecraft mc) {
		int da = 0, alle = 0;
		for (int z = 0; z < plan.l; z += 3) {
			for (int x = 0; x < plan.w; x += 3) {
				int i = plan.index(x, plan.sockel - 1, z);
				int[] w = Burgvorschau.welt(tor, vorne, x + Bauplan.VERSATZ, z + Bauplan.VERSATZ);
				if (!plan.setzbar(i) || !Burgvorschau.geladen(mc, w[0] >> 4, w[1] >> 4)) {
					continue;
				}
				alle++;
				if (mc.level.getBlockState(new BlockPos(w[0], tor.getY() + plan.sockel - 1, w[1])).is(plan.zustaende[i].getBlock())) {
					da++;
				}
			}
		}
		return alle > 0 && da * 2 >= alle;
	}

	private void restStarten(Minecraft mc, LocalPlayer p) {
		BaritoneRahmen.befehl("stop");
		baut = false;
		bauGruppe = new ArrayList<>();
		restGemacht = true;
		schritt = Schritt.REST;
		restRunde = 1;
		restDurch.clear();
		restUnerreichbar.clear();
		restPhase = 0;
		restAnfang = restListe(mc).size();
		warte = 10;
		chat(p, "§eJetzt setzt er die letzten " + zahl(restAnfang) + " Blöcke einzeln.§r Die Gerüst-Erde lässt er liegen.");
	}

	/** Stopp oder Schutz: nichts mehr abbauen, den Block danach neu ansetzen. */
	private void restAnhalten(Minecraft mc) {
		if (schritt == Schritt.REST && mc.gameMode != null) {
			mc.gameMode.stopDestroyBlock();
		}
		if (restPhase != 0 && restZiel != null) {
			restDurch.remove(restZiel);
		}
		restPhase = 0;
	}

	/** Alle Stellen {x, y, z, Sorte} in der Welt, an denen noch etwas fehlt (ohne falsche Blöcke, die rührt er nicht an). */
	private List<int[]> restListe(Minecraft mc) {
		List<int[]> l = new ArrayList<>();
		for (int yy = von; yy <= bis; yy++) {
			for (int z = 0; z < plan.l; z++) {
				for (int x = 0; x < plan.w; x++) {
					int i = plan.index(x, yy, z);
					if (!plan.setzbar(i) || !gehoert(x, z)) {
						continue;
					}
					int[] w = Burgvorschau.welt(tor, vorne, x + Bauplan.VERSATZ, z + Bauplan.VERSATZ);
					if (!Burgvorschau.geladen(mc, w[0] >> 4, w[1] >> 4)) {
						continue;
					}
					BlockState ist = mc.level.getBlockState(new BlockPos(w[0], tor.getY() + yy, w[1]));
					if (!ist.is(plan.zustaende[i].getBlock()) && !falsch(ist, plan.zustaende[i])) {
						l.add(new int[] { w[0], tor.getY() + yy, w[1], i });
					}
				}
			}
		}
		return l;
	}

	/** Die Seite von ziel, an deren Nachbarn man von diesen Augen aus setzen kann (der nächste). null = keiner in Reichweite. */
	private static Direction restNachbar(Minecraft mc, BlockPos ziel, Vec3 augen) {
		Direction beste = null;
		double besteWeite = REST_REICHWEITE * REST_REICHWEITE;
		for (Direction d : Direction.values()) {
			BlockPos n = ziel.relative(d);
			if (mc.level.getBlockState(n).getCollisionShape(mc.level, n).isEmpty() || mc.level.getBlockEntity(n) != null) {
				continue;
			}
			double weite = new AABB(n).distanceToSqr(augen);
			if (weite <= besteWeite) {
				beste = d;
				besteWeite = weite;
			}
		}
		return beste;
	}

	/** Plätze, auf denen er stehen und von dort den Block setzen kann: unter freiem Himmel zuerst, dann die nächsten. */
	private List<BlockPos> restStehplaetze(Minecraft mc, LocalPlayer p, BlockPos ziel) {
		List<BlockPos> l = new ArrayList<>();
		for (int dy = -6; dy <= 4; dy++) {
			for (int dx = -5; dx <= 5; dx++) {
				for (int dz = -5; dz <= 5; dz++) {
					BlockPos f = ziel.offset(dx, dy, dz);
					if (f.equals(ziel) || f.above().equals(ziel) || restUnerreichbar.contains(f) || !frei(mc, f) || !frei(mc, f.above())
							|| frei(mc, f.below())) {
						continue;
					}
					if (restNachbar(mc, ziel, new Vec3(f.getX() + 0.5, f.getY() + 1.62, f.getZ() + 0.5)) != null) {
						l.add(f);
					}
				}
			}
		}
		Vec3 hier = p.position();
		l.sort(java.util.Comparator.comparingDouble(
				(BlockPos f) -> Vec3.atBottomCenterOf(f).distanceTo(hier) + (mc.level.canSeeSky(f) ? 0 : 1000)));
		return l.size() > 5 ? new ArrayList<>(l.subList(0, 5)) : l;
	}

	private boolean restInReichweite(Minecraft mc, LocalPlayer p) {
		return p.onGround() && restNachbar(mc, restZiel, p.getEyePosition()) != null && !p.getBoundingBox().intersects(new AABB(restZiel));
	}

	private void restBauen(Minecraft mc, LocalPlayer p) {
		if (mc.gui.screen() != null || mc.gameMode == null) {
			return;
		}
		if (restPhase == 0) {
			if (!sockelSteht(mc)) { // z. B. wegen Abwesenheit zum Spawn gebracht
				stoppen(mc, "§cDu bist nicht mehr an der Burg.§r Bauen angehalten. Geh zurück und klick " + weiterKnopf() + ".");
				return;
			}
			if (FunkTerminal.inventarVoll(p)) {
				platzMachen(mc);
				return;
			}
			restNaechster(mc, p);
			return;
		}
		restTicks++;
		if (mc.level.getBlockState(restZiel).is(plan.zustaende[restSorte].getBlock()) && (restPhase == 1 || restTicks >= 12)) {
			BaritoneRahmen.befehl("stop");
			restPhase = 0; // steht
			return;
		}
		if (restPhase == 2) {
			if (restTicks >= 12) { // der Server hat ihn nicht angenommen: von woanders versuchen
				restSchlecht.add(p.blockPosition());
				restWeiter(null, false);
			}
			return;
		}
		// Phase 1: hingehen, bis der Block in Reichweite ist. Wo es schon einmal nicht ging, nicht nochmal versuchen.
		if (restInReichweite(mc, p) && !restSchlecht.contains(p.blockPosition())) {
			if (restGeht) {
				restGeht = false;
				BaritoneRahmen.befehl("stop");
				warte = 3; // erst stehen bleiben
				return;
			}
			restSetzen(mc, p);
			return;
		}
		if (!restGeht) { // gestoppt, aber doch noch nicht nah genug: weiter zum Stehplatz
			restWeiter(null, false);
			return;
		}
		if (restTicks % 40 == 0 && !geruestErde(mc, p)) {
			return; // holt Erde zum Hochbauen, danach geht er weiter
		}
		if (restTicks % 200 == 0) { // alle 10 Sekunden: geht es voran?
			boolean steht = p.position().distanceTo(restPos) < 1;
			restPos = p.position();
			if (steht || restTicks > 20 * 180) {
				restWeiter(restPlaetze.get(restPlatzNr), true);
			}
		}
	}

	private boolean restGeht; // Baritone ist gerade unterwegs zum Stehplatz

	/** Sucht den nächsten fehlenden Block (den nächstgelegenen) und holt, was er dafür braucht. Keiner mehr: Runde fertig. */
	private void restNaechster(Minecraft mc, LocalPlayer p) {
		int[] beste = null;
		double besteWeite = Double.MAX_VALUE;
		List<int[]> offen = restListe(mc);
		for (int[] b : offen) {
			BlockPos pos = new BlockPos(b[0], b[1], b[2]);
			double weite = Vec3.atCenterOf(pos).distanceTo(p.position());
			if (weite < besteWeite && !leer.contains(b[3]) && !restDurch.contains(pos)) {
				beste = b;
				besteWeite = weite;
			}
		}
		if (beste == null) {
			if (restRunde < 2 && !restDurch.isEmpty() && !offen.isEmpty()) { // noch einmal alle, die nicht gingen
				restRunde++;
				restDurch.clear();
				restUnerreichbar.clear();
				return;
			}
			restFertig(mc, p, offen.size());
			return;
		}
		index = beste[3];
		item = plan.zustaende[index].getBlock().asItem();
		if (FunkTerminal.anzahl(p, item) == 0) {
			int n = 0;
			for (int[] b : offen) {
				n += b[3] == index ? 1 : 0;
			}
			zweck = Zweck.HOLEN_REST;
			terminal.holen(mc, item, Math.min(n, 64));
			return;
		}
		if (!geruestErde(mc, p)) {
			return;
		}
		restZiel = new BlockPos(beste[0], beste[1], beste[2]);
		restSorte = index;
		restDurch.add(restZiel);
		restErde = 0;
		restSchlecht.clear();
		restPlaetze = restStehplaetze(mc, p, restZiel);
		restPlatzNr = -1;
		restTicks = 0;
		restPos = p.position();
		restPhase = 1;
		restGeht = false;
		if (restInReichweite(mc, p) && !restSchlecht.contains(p.blockPosition())) {
			return; // steht schon richtig: nächsten Tick setzen
		}
		restWeiter(null, false);
	}

	/** Zum nächsten Stehplatz für diesen Block. unerreichbar = von "dort" ging es nicht. Keiner mehr: nächster Block. */
	private void restWeiter(BlockPos dort, boolean unerreichbar) {
		BaritoneRahmen.befehl("stop");
		restGeht = false;
		if (unerreichbar) {
			restUnerreichbar.add(dort);
		}
		do {
			restPlatzNr++;
		} while (restPlatzNr < restPlaetze.size() && (restUnerreichbar.contains(restPlaetze.get(restPlatzNr))
				|| restSchlecht.contains(restPlaetze.get(restPlatzNr))));
		if (restPlatzNr >= restPlaetze.size()) {
			restPhase = 0;
			warte = 5;
			return;
		}
		BlockPos f = restPlaetze.get(restPlatzNr);
		restPhase = 1;
		restTicks = 0;
		restGeht = true;
		restPos = Minecraft.getInstance().player.position();
		BaritoneRahmen.befehl("goto " + f.getX() + " " + f.getY() + " " + f.getZ());
	}

	/** Schaut hin und setzt den Block an seinen Nachbarn. Liegt genau dort Gerüst-Erde, muss nur die eine weg. */
	private void restSetzen(Minecraft mc, LocalPlayer p) {
		Direction d = restNachbar(mc, restZiel, p.getEyePosition());
		Vec3 blick = Vec3.atCenterOf(restZiel).subtract(p.getEyePosition());
		p.setYRot((float) Math.toDegrees(Math.atan2(-blick.x, blick.z)));
		p.setXRot((float) -Math.toDegrees(Math.atan2(blick.y, Math.hypot(blick.x, blick.z))));
		if (mc.level.getBlockState(restZiel).is(Blocks.DIRT)) {
			if (++restErde > 100) {
				mc.gameMode.stopDestroyBlock();
				restPhase = 0; // geht nicht weg
				return;
			}
			mc.gameMode.continueDestroyBlock(restZiel, Direction.UP);
			return;
		}
		Item it = plan.zustaende[restSorte].getBlock().asItem();
		int slot = -1;
		for (int s = 0; s < 8; s++) { // Slot 9 (Nummer 8) nie
			if (p.getInventory().getItem(s).is(it)) {
				slot = s;
				break;
			}
		}
		if (slot < 0) {
			if (FunkTerminal.anzahl(p, it) == 0 || ++restErde > 40) {
				restPhase = 0; // Material ist weg oder kommt nicht in die Hotbar
				return;
			}
			versorgung.sofortNachlegen(mc, p, it, Versorgung.ERDE_SLOT);
			warte = 5;
			return;
		}
		Direction seite = d.getOpposite();
		BlockPos n = restZiel.relative(d);
		Vec3 klick = Vec3.atCenterOf(n).add(seite.getStepX() * 0.5, seite.getStepY() * 0.5, seite.getStepZ() * 0.5);
		p.getInventory().setSelectedSlot(slot);
		mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, new BlockHitResult(klick, seite, n, false));
		restPhase = 2;
		restTicks = 0;
	}

	private void restFertig(Minecraft mc, LocalPlayer p, int offen) {
		BaritoneRahmen.befehl("stop");
		restPhase = 0;
		System.out.println("[Tittow Panel] Rest: " + (restAnfang - offen) + " von " + restAnfang + " Blöcken gesetzt");
		if (offen > 0) {
			chat(p, "§e" + (restAnfang - offen) + " von " + restAnfang + " gesetzt.§r Bei den anderen hat es nicht geklappt.");
			restStellenMelden(mc, p);
		}
		abschnittFertig(mc);
	}

	// ---- Gerüst wieder abbauen ---------------------------------------------------------------------

	/** Nach der letzten Schicht: Erd-Blöcke, die nicht zum Bauplan gehören (Gerüst), wieder abbauen. */
	private void aufraeumenStarten(Minecraft mc, LocalPlayer p) {
		if (teil == INNEN) { // die Gerüst-Erde bleibt bei den Innengebäuden liegen
			abschnittFertig(mc);
			return;
		}
		if (teilBau) {
			Erdspur.aufraeumen(mc.level); // Stellen vergessen, an denen inzwischen keine Erde mehr steht
		}
		int n = geruestBloecke(mc);
		if (n == 0) {
			abschnittFertig(mc);
			return;
		}
		chat(p, "Jetzt baut er sein Erd-Gerüst wieder ab (" + n + " Blöcke).");
		// allowBreak bleibt aus: er darf nur Erde abbauen (allowBreakAnyway), nie den fertigen Boden aufgraben
		BaritoneRahmen.einstellung("allowBreak", false);
		if (!aufraeumenAuftrag()) {
			abschnittFertig(mc);
			return;
		}
		schritt = Schritt.AUFRAEUMEN;
		versuch = 0;
		aufpassTicks = 0;
		stillstand = 0;
		letzterRest = n;
		warte = 40;
	}

	private void aufraeumen(Minecraft mc, LocalPlayer p) {
		if (FunkTerminal.inventarVoll(p)) {
			platzMachen(mc); // die abgebaute Erde ins Funk-Terminal, sonst bleibt sie am Boden liegen
			return;
		}
		if (BaritoneRahmen.bautGerade()) {
			if (++aufpassTicks >= 600) { // alle 30 Sekunden: wird es weniger?
				aufpassTicks = 0;
				int n = geruestBloecke(mc);
				if (n < letzterRest) {
					letzterRest = n;
					stillstand = 0;
				} else if (++stillstand >= 4) {
					BaritoneRahmen.befehl("stop");
				}
			}
			return;
		}
		int n = geruestBloecke(mc);
		if (n > 0 && ++versuch < 3 && aufraeumenAuftrag()) {
			warte = 40;
			return;
		}
		BaritoneRahmen.einstellung("allowBreak", false);
		if (n > 0) {
			chat(p, n + " Erd-Blöcke vom Gerüst sind noch da – bitte selbst abbauen.");
		}
		// zur Sicherheit nochmal nachsehen: fehlt doch noch etwas (z. B. ein Loch), wird nachgebessert
		long fehlt = offenGesamt(mc);
		if (fehlt > 0 && nachbessern < 2) {
			nachbessern++;
			chat(p, "Es fehlen noch " + zahl(fehlt) + " Blöcke – er bessert nach.");
			schritt = Schritt.BAUEN;
			nachholRunde = 0;
			if (teilBau) {
				vonVorn(mc, p);
			} else {
				y = von;
			}
			schichtSorten = sortenDerSchicht(y);
			feld = null;
			feldNr = feldAnfang();
			runde = 0;
			fortschrittInRunde = false;
			schichtAngesagt = false;
			baut = false;
			warte = 20;
			return;
		}
		abschnittFertig(mc);
	}

	/** Baritone soll alle Gerüst-Erde im Abschnitt (und ein paar Blöcke darüber) abbauen. */
	private boolean aufraeumenAuftrag() {
		int[] a = Burgvorschau.welt(tor, vorne, Bauplan.VERSATZ, Bauplan.VERSATZ);
		int[] b = Burgvorschau.welt(tor, vorne, Bauplan.VERSATZ + plan.w - 1, Bauplan.VERSATZ + plan.l - 1);
		int oben = bis + GERUEST_HOEHE, unten = von;
		int x0 = Math.min(a[0], b[0]), x1 = Math.max(a[0], b[0]), z0 = Math.min(a[1], b[1]), z1 = Math.max(a[1], b[1]);
		if (teilBau) { // auch die Erde, die er außerhalb der Burg gesetzt hat
			for (BlockPos e : Erdspur.alle()) {
				x0 = Math.min(x0, e.getX());
				x1 = Math.max(x1, e.getX());
				z0 = Math.min(z0, e.getZ());
				z1 = Math.max(z1, e.getZ());
				unten = Math.min(unten, e.getY() - tor.getY());
				oben = Math.max(oben, e.getY() - tor.getY());
			}
		}
		BlockPos ecke = new BlockPos(x0, tor.getY() + unten, z0);
		int breitX = x1 - x0 + 1, laengeZ = z1 - z0 + 1;
		Minecraft mc = Minecraft.getInstance();
		BlockState luft = Blocks.AIR.defaultBlockState();
		return BaritoneRahmen.planBauen("Tittow Gerüst weg", ecke, breitX, oben - unten + 1, laengeZ, (wx, wy, wz) -> {
			int[] m = Burgvorschau.plan(tor, vorne, wx, wz);
			int yy = wy - tor.getY();
			return istGeruest(mc, m[0] - Bauplan.VERSATZ, yy, m[1] - Bauplan.VERSATZ, new BlockPos(wx, wy, wz)) ? luft : null;
		});
	}

	/**
	 * Erde über dem Abschnitt, wo laut Bauplan nichts hingehört = Gerüst. Erde unten im hohlen Sockel (unter dem
	 * Boden) bleibt liegen: die sieht man nicht, und um da hinzukommen, müsste er den fertigen Boden aufgraben.
	 */
	private boolean istGeruest(Minecraft mc, int px, int yy, int pz, BlockPos pos) {
		if (teilBau && Erdspur.enthaelt(pos)) { // die hat er nachweislich selbst gesetzt, auch außerhalb der Burg
			boolean mauerHier = (teil == INNEN || Bauplan.mauerRing(px, pz)) && plan.index(px, yy, pz) != 0;
			return !mauerHier && mc.level.getBlockState(pos).is(Blocks.DIRT);
		}
		if (px < 0 || pz < 0 || px >= plan.w || pz >= plan.l) {
			return false;
		}
		if (teilBau) {
			// über dem Sockel, an der Mauer: Erde ist dort immer sein Gerüst (außer wo die Mauer selbst hingehört)
			if (yy < von || mauerNah == null || !mauerNah[pz * plan.w + px]
					|| (teil == INNEN || Bauplan.mauerRing(px, pz)) && plan.index(px, yy, pz) != 0) {
				return false;
			}
			return mc.level.getBlockState(pos).is(Blocks.DIRT);
		}
		if (yy <= bis) {
			return false;
		}
		if (yy < plan.h && plan.index(px, yy, pz) != 0) {
			return false; // da gehört etwas hin
		}
		return mc.level.getBlockState(pos).is(Blocks.DIRT);
	}

	private int geruestBloecke(Minecraft mc) {
		int n = 0;
		for (int yy = von; yy <= bis + GERUEST_HOEHE; yy++) {
			for (int z = 0; z < plan.l; z++) {
				for (int x = 0; x < plan.w; x++) {
					if (teilBau && !mauerNah[z * plan.w + x]) {
						continue; // weit weg von der Mauer: da hat er nichts gebaut
					}
					int[] w = Burgvorschau.welt(tor, vorne, x + Bauplan.VERSATZ, z + Bauplan.VERSATZ);
					if (mc.level.hasChunk(w[0] >> 4, w[1] >> 4) && istGeruest(mc, x, yy, z, new BlockPos(w[0], tor.getY() + yy, w[1]))) {
						n++;
					}
				}
			}
		}
		if (teilBau) { // dazu die eigene Erde, die oben nicht mitgezählt wurde (außerhalb der Burg oder tiefer)
			for (BlockPos e : Erdspur.alle()) {
				int[] m = Burgvorschau.plan(tor, vorne, e.getX(), e.getZ());
				int px = m[0] - Bauplan.VERSATZ, pz = m[1] - Bauplan.VERSATZ, yy = e.getY() - tor.getY();
				boolean schonGezaehlt = px >= 0 && pz >= 0 && px < plan.w && pz < plan.l && mauerNah[pz * plan.w + px]
						&& yy >= von && yy <= bis + GERUEST_HOEHE;
				if (!schonGezaehlt && mc.level.hasChunk(e.getX() >> 4, e.getZ() >> 4) && istGeruest(mc, px, yy, pz, e)) {
					n++;
				}
			}
		}
		return n;
	}

	private void holen(Minecraft mc, LocalPlayer p) {
		if (FunkTerminal.freiePlaetze(p) <= 5) {
			platzMachen(mc); // Inventar fast voll: erst ablegen, sonst kommt nichts heraus und er denkt, es ist alle
			return;
		}
		zweck = Zweck.HOLEN;
		holVorher = FunkTerminal.anzahl(p, item);
		int rest = fehlenHier(mc, index); // nur diese eine Sorte
		terminal.holen(mc, item, Math.min(Math.max(rest - holVorher, 64), 64 * 5)); // höchstens 5 Stapel auf einmal
	}

	/** Alles ablegen, was nicht gebraucht wird (die aktuelle Sorte und die Gerüst-Erde bleiben). Hilft das mehrmals nicht: anhalten. */
	private void platzMachen(Minecraft mc) {
		if (++platzFehler > 3) {
			stoppen(mc, "§cDas Inventar ist zu voll§r (nur eigene Sachen drin). Mach ein paar Plätze frei und klick " + weiterKnopf() + ".");
			return;
		}
		zweck = Zweck.ABLEGEN;
		terminal.ablegen(mc, behalten(schritt == Schritt.AUFRAEUMEN ? null : item));
	}

	/** Was beim Ablegen im Inventar bleibt: die eigenen Sachen vom Start, die Gerüst-Erde und (falls angegeben) das Baumaterial. */
	private Map<String, Integer> behalten(Item auch) {
		Map<String, Integer> m = new HashMap<>(start);
		m.put(FunkTerminal.schluessel(new ItemStack(Items.DIRT)), teilBau ? 320 : 100000); // bei der Mauer: 5 Stapel, der Rest ins Lager
		if (auch != null) {
			m.put(FunkTerminal.schluessel(new ItemStack(auch)), 100000);
			for (int n = 0; n < bauGruppe.size(); n++) { // die anderen Sorten der Gruppe auch
				m.put(FunkTerminal.schluessel(new ItemStack(gruppeItem(n))), 100000);
			}
		}
		return m;
	}

	/** Gibt Baritone die aktuelle Schicht, nur mit der aktuellen Blocksorte. */
	private boolean passStarten() {
		// nur das aktuelle Feld (kurze Wege, weniger Hin und Her)
		final int[] f = feld != null ? feld : new int[] { 0, 0, plan.w - 1, plan.l - 1 };
		final int[] v = mitFeld(); // Reste vom Feld davor gleich mit
		int[] u = v == null ? f
				: new int[] { Math.min(f[0], v[0]), Math.min(f[1], v[1]), Math.max(f[2], v[2]), Math.max(f[3], v[3]) };
		int[] a = Burgvorschau.welt(tor, vorne, Bauplan.VERSATZ + u[0], Bauplan.VERSATZ + u[1]);
		int[] b = Burgvorschau.welt(tor, vorne, Bauplan.VERSATZ + u[2], Bauplan.VERSATZ + u[3]);
		BlockPos ecke = new BlockPos(Math.min(a[0], b[0]), tor.getY() + y, Math.min(a[1], b[1]));
		int breitX = Math.abs(a[0] - b[0]) + 1, laengeZ = Math.abs(a[1] - b[1]) + 1;
		final int schicht = y;
		final boolean[] dabei = new boolean[plan.ids.length]; // die Sorten der Gruppe
		dabei[index] = true;
		for (int j : bauGruppe) {
			dabei[j] = true;
		}
		falscheMelden(f, dabei);
		if (v != null) {
			falscheMelden(v, dabei);
		}
		final net.minecraft.world.level.Level welt = Minecraft.getInstance().level;
		return BaritoneRahmen.planBauen("Tittow Burg", ecke, breitX, 1, laengeZ, (wx, wy, wz) -> {
			if (wy != tor.getY() + schicht) {
				return null;
			}
			int[] m = Burgvorschau.plan(tor, vorne, wx, wz);
			int px = m[0] - Bauplan.VERSATZ, pz = m[1] - Bauplan.VERSATZ;
			boolean inF = px >= f[0] && px <= f[2] && pz >= f[1] && pz <= f[3];
			boolean inV = v != null && px >= v[0] && px <= v[2] && pz >= v[1] && pz <= v[3];
			if (!inF && !inV) {
				return null;
			}
			if (!gehoert(px, pz) || !imFeld(inF ? f : v, px, pz)) {
				return null; // das Innere der Burg bleibt frei (innen: nur die Gruppe, die gerade dran ist)
			}
			int i = plan.index(px, schicht, pz);
			if (!dabei[i]) {
				return null;
			}
			BlockState soll = plan.zustaende[i];
			// steht dort ein falscher Block (nicht Erde), kann er ihn nicht abbauen: auslassen, sonst zittert er dort herum
			return welt != null && falsch(welt.getBlockState(new BlockPos(wx, wy, wz)), soll) ? null : soll;
		});
	}

	/** Ein Block, der dort nicht hingehört und den er nicht abbauen darf (alles außer Luft, Wasser, Gras, Erde und dem richtigen). */
	private static boolean falsch(BlockState ist, BlockState soll) {
		return !ist.isAir() && !ist.canBeReplaced() && ist.getFluidState().isEmpty() && !ist.is(Blocks.DIRT)
				&& !ist.is(soll.getBlock());
	}

	/** Index der gemerkten Stelle in der gespeicherten Liste, -1 = nicht gemerkt. */
	private int gemerkt(BlockPos b) {
		List<int[]> l = einstellungen.burgFalsche;
		for (int i = 0; i < l.size(); i++) {
			int[] k = l.get(i);
			if (k[0] == b.getX() && k[1] == b.getY() && k[2] == b.getZ()) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * Sagt im Chat, wo im Feld ein falscher Block steht, wo eigentlich die aktuelle Sorte hin soll. Jede Stelle wird
	 * gemerkt (auch nach dem Neu-Joinen) und nur einmal gemeldet. Ist der Block inzwischen weg, wird sie wieder vergessen.
	 */
	private void falscheMelden(int[] f, boolean[] dabei) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || mc.player == null) {
			return;
		}
		int neu = 0;
		boolean geaendert = false;
		for (int pz = f[1]; pz <= f[3]; pz++) {
			for (int px = f[0]; px <= f[2]; px++) {
				int i = plan.index(px, y, pz);
				if (!dabei[i] || !gehoert(px, pz) || !imFeld(f, px, pz)) {
					continue;
				}
				BlockState soll = plan.zustaende[i];
				int[] w = Burgvorschau.welt(tor, vorne, px + Bauplan.VERSATZ, pz + Bauplan.VERSATZ);
				BlockPos b = new BlockPos(w[0], tor.getY() + y, w[1]);
				BlockState ist = mc.level.getBlockState(b);
				int g = gemerkt(b);
				if (!falsch(ist, soll)) {
					if (g >= 0) { // ist weg: vergessen
						einstellungen.burgFalsche.remove(g);
						geaendert = true;
					}
					continue;
				}
				if (g >= 0) {
					continue; // schon gemeldet und gemerkt
				}
				einstellungen.burgFalsche.add(new int[] { b.getX(), b.getY(), b.getZ() });
				geaendert = true;
				if (++neu <= 3) {
					chat(mc.player, "§eFalscher Block§r bei " + b.getX() + " " + b.getY() + " " + b.getZ() + ": "
							+ ist.getBlock().getName().getString() + " statt " + soll.getBlock().getName().getString()
							+ ". Den baut er nicht ab, mach ihn bitte weg, dann setzt er dort später den richtigen.");
				}
			}
		}
		if (neu > 3) {
			chat(mc.player, "§eUnd noch " + (neu - 3) + " falsche Blöcke mehr§r in diesem Feld.");
		}
		if (geaendert) {
			einstellungen.speichern();
		}
	}

	/**
	 * Alle gemerkten falschen Blöcke: erst die vergessen, die inzwischen weg sind (nur wo die Welt geladen ist),
	 * dann die übrigen mit X Y Z in den Chat (höchstens 10). Beim Losbauen und am Ende.
	 */
	private void falscheUebersicht(Minecraft mc, LocalPlayer p) {
		if (plan == null || tor == null || mc.level == null) {
			return;
		}
		boolean geaendert = einstellungen.burgFalsche.removeIf(k -> {
			if (!mc.level.hasChunk(k[0] >> 4, k[2] >> 4)) {
				return false; // nicht geladen: weiter merken
			}
			int[] m = Burgvorschau.plan(tor, vorne, k[0], k[2]);
			int i = plan.index(m[0] - Bauplan.VERSATZ, k[1] - tor.getY(), m[1] - Bauplan.VERSATZ);
			return !plan.setzbar(i) || !falsch(mc.level.getBlockState(new BlockPos(k[0], k[1], k[2])), plan.zustaende[i]);
		});
		if (geaendert) {
			einstellungen.speichern();
		}
		List<int[]> l = einstellungen.burgFalsche;
		if (l.isEmpty()) {
			return;
		}
		chat(p, "§eGemerkt: " + l.size() + " falsche Blöcke§r stehen noch, wo Burgblöcke hin sollen. Bitte wegmachen (X Y Z):");
		for (int n = 0; n < Math.min(10, l.size()); n++) {
			int[] k = l.get(n);
			chat(p, " " + k[0] + " " + k[1] + " " + k[2] + " – "
					+ mc.level.getBlockState(new BlockPos(k[0], k[1], k[2])).getBlock().getName().getString());
		}
		if (l.size() > 10) {
			chat(p, " … und noch " + (l.size() - 10) + " mehr.");
		}
	}

	/** Wie viele Stellen der aktuellen Sorten (Gruppe) im aktuellen Feld (ohne Feld: in der ganzen Schicht) noch nicht stimmen. */
	private int rest(Minecraft mc) {
		if (bauGruppe.isEmpty()) {
			return fehlenHier(mc, index);
		}
		int n = 0;
		for (int j : bauGruppe) {
			n += fehlenHier(mc, j);
		}
		return n;
	}

	// ---- Mehrere Sorten zugleich (Hotbar-Plätze 6, 3, 4 und 7) ----------------------------------------

	private int[] gruppeSlot = new int[0]; // Hotbar-Platz je Sorte der Gruppe (-1 = keiner frei)

	/**
	 * Hotbar-Plätze für Baublöcke: Slot 6 immer, Slot 3, 4 und 7 nur, wenn dort nichts oder ein Block liegt (kein Werkzeug).
	 * Die Virtuelle Werkbank darf in Slot 7 liegen: die holt er zum Craften selbst dorthin und tauscht sie danach wieder hoch.
	 */
	private List<Integer> bauSlots(LocalPlayer p) {
		List<Integer> l = new ArrayList<>();
		for (int s : BAU_SLOTS) {
			ItemStack st = p.getInventory().getItem(s);
			if (s == Versorgung.ERDE_SLOT || st.isEmpty() || st.getItem() instanceof net.minecraft.world.item.BlockItem
					|| s == 6 && Herstellen.werkbankItem(st)) {
				l.add(s);
			}
		}
		return l;
	}

	private Item gruppeItem(int n) {
		return plan.zustaende[bauGruppe.get(n)].getBlock().asItem();
	}

	/**
	 * Verteilt die Sorten der Gruppe auf die Hotbar-Plätze (was schon in einem Platz liegt, bleibt dort) und legt nach.
	 * true = alle liegen in ihrem Platz.
	 */
	private boolean gruppeImSlot(Minecraft mc, LocalPlayer p, List<Integer> slots) {
		Inventory inv = p.getInventory();
		gruppeSlot = new int[bauGruppe.size()];
		java.util.Arrays.fill(gruppeSlot, -1);
		List<Integer> frei = new ArrayList<>(slots);
		for (int n = 0; n < bauGruppe.size(); n++) {
			for (int i = 0; i < frei.size(); i++) {
				if (inv.getItem(frei.get(i)).is(gruppeItem(n))) {
					gruppeSlot[n] = frei.remove(i);
					break;
				}
			}
		}
		for (int n = 0; n < bauGruppe.size(); n++) {
			if (gruppeSlot[n] < 0 && !frei.isEmpty()) {
				gruppeSlot[n] = frei.remove(0);
			}
		}
		for (int n = 0; n < bauGruppe.size(); n++) {
			if (gruppeSlot[n] >= 0 && !inv.getItem(gruppeSlot[n]).is(gruppeItem(n))) {
				versorgung.sofortNachlegen(mc, p, gruppeItem(n), gruppeSlot[n]);
				return false;
			}
		}
		return true;
	}

	// ---- Hochspringen und den Block unter sich setzen ------------------------------------------------

	private int hochTicks = -1;    // >= 0: springt gerade hoch, um den Block unter sich zu setzen
	private boolean hochNachSchicht; // eine Höhe ist fertig: einmal schauen, ob er sich hochsetzen kann
	private BlockPos hochZiel;
	private int hochSlot;
	private final java.util.Set<BlockPos> hochVersucht = new java.util.HashSet<>(); // dort nicht nochmal probieren

	private int hochHolWarte;      // so lange wartet er schon, dass der passende Block in die Hotbar kommt
	private boolean hochGeholt;    // für diesen Sprung schon aus dem Funk-Terminal geholt

	/**
	 * Nur wenn eine Höhe fertig ist und es zur nächsten hoch geht: Stehen seine Füße genau auf einer Stelle, wo in der
	 * neuen Höhe ein Block hin soll? Dann hochspringen und genau diesen Block unter sich setzen, so steht er gleich auf
	 * der neuen Höhe. Hat er die Sorte nicht in der Hotbar, holt er sie erst: aus dem Inventar nach Slot 6, sonst aus
	 * dem Funk-Terminal. 1 = springt jetzt, 2 = holt erst den Block (gleich nochmal fragen), 0 = geht hier nicht.
	 */
	private int hochsetzenStarten(Minecraft mc, LocalPlayer p) {
		if (!p.onGround() || y > bis) {
			return 0;
		}
		BlockPos f = p.blockPosition();
		if (f.getY() - tor.getY() != y || hochVersucht.contains(f)) {
			return 0;
		}
		int[] m = Burgvorschau.plan(tor, vorne, f.getX(), f.getZ());
		int px = m[0] - Bauplan.VERSATZ, pz = m[1] - Bauplan.VERSATZ;
		if (!gehoert(px, pz)) {
			return 0;
		}
		int i = plan.index(px, y, pz);
		if (!plan.setzbar(i)) {
			return 0;
		}
		BlockPos unten = f.below();
		if (!mc.level.getBlockState(f).canBeReplaced() || !mc.level.getBlockState(f.above(2)).isAir()
				|| mc.level.getBlockState(unten).getCollisionShape(mc.level, unten).isEmpty()) {
			return 0; // schon was da, kein Platz für den Kopf, oder nichts drunter, an das er setzen kann
		}
		Item it = plan.zustaende[i].getBlock().asItem();
		int slot = -1;
		for (int s = 0; s < 8; s++) { // Slot 9 (Nummer 8) nie
			if (p.getInventory().getItem(s).is(it)) {
				slot = s;
				break;
			}
		}
		if (slot < 0) {
			// den passenden Block extra holen: liegt er oben im Inventar, nach Slot 6; sonst aus dem Funk-Terminal
			if (++hochHolWarte > 80) {
				return 0; // klappt nicht: dann macht das Baritone wie sonst
			}
			if (FunkTerminal.anzahl(p, it) > 0) {
				versorgung.sofortNachlegen(mc, p, it, Versorgung.ERDE_SLOT);
				warte = 5;
				return 2;
			}
			if (!hochGeholt && !leer.contains(i)) {
				hochGeholt = true;
				index = i;
				item = it;
				holen(mc, p);
				return 2;
			}
			return 0; // auch im Terminal keiner
		}
		BaritoneRahmen.befehl("stop");
		hochZiel = f;
		hochSlot = slot;
		hochTicks = 0;
		hochVersucht.add(f);
		return 1;
	}

	/** Springen, nach unten schauen und oben in der Luft den Block auf den Block darunter setzen (höchstens gut 1 Sekunde). */
	private void hochsetzen(Minecraft mc, LocalPlayer p) {
		hochTicks++;
		p.getInventory().setSelectedSlot(hochSlot);
		p.setXRot(90f); // nach unten
		mc.options.keyJump.setDown(hochTicks <= 3);
		boolean frei = mc.level.getBlockState(hochZiel).canBeReplaced();
		if (frei && p.getY() >= hochZiel.getY() + 1.0) { // Füße über der Stelle: jetzt setzen
			BlockPos unten = hochZiel.below();
			mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND,
					new BlockHitResult(new Vec3(unten.getX() + 0.5, unten.getY() + 1.0, unten.getZ() + 0.5), Direction.UP, unten, false));
			frei = mc.level.getBlockState(hochZiel).canBeReplaced();
		}
		if (!frei || hochTicks > 25) {
			mc.options.keyJump.setDown(false);
			hochTicks = -1;
			if (!frei) {
				System.out.println("[Tittow Panel] Bauen: neue Höhe " + y + ", hochgesprungen und Block unter sich gesetzt bei "
						+ hochZiel.toShortString());
			}
			warte = 5; // dann wie gewohnt mit der neuen Höhe weiter
		}
	}

	/** Beim Bauen: die Hotbar-Plätze der Gruppe voll halten (aus dem oberen Inventar). */
	private void gruppeNachlegen(Minecraft mc, LocalPlayer p) {
		if (gruppeSlot.length != bauGruppe.size()) {
			versorgung.nachlegen(mc, p, item);
			return;
		}
		for (int n = 0; n < bauGruppe.size(); n++) {
			if (gruppeSlot[n] >= 0) {
				versorgung.nachlegen(mc, p, gruppeItem(n), gruppeSlot[n]);
			}
		}
	}

	/** z. B. "Tiefenschieferfliesen, Netherziegel" (für Meldungen). */
	private String gruppeNamen() {
		if (bauGruppe.isEmpty()) {
			return new ItemStack(item).getHoverName().getString();
		}
		StringBuilder sb = new StringBuilder();
		for (int n = 0; n < bauGruppe.size(); n++) {
			sb.append(n > 0 ? ", " : "").append(new ItemStack(gruppeItem(n)).getHoverName().getString());
		}
		return sb.toString();
	}

	/** Wie viele Stellen in der aktuellen Höhe noch nicht stimmen: nur Sorte "sorte" (-1 = alle), nur im Feld f (null = überall). */
	private int fehlen(Minecraft mc, int sorte, int[] f) {
		int n = 0;
		int x0 = f != null ? f[0] : 0, z0 = f != null ? f[1] : 0;
		int x1 = f != null ? f[2] : plan.w - 1, z1 = f != null ? f[3] : plan.l - 1;
		for (int z = z0; z <= z1; z++) {
			for (int x = x0; x <= x1; x++) {
				int i = plan.index(x, y, z);
				if ((sorte >= 0 ? i != sorte : !plan.setzbar(i)) || !gehoert(x, z) || !imFeld(f, x, z) || stimmt(mc, x, z, i)) {
					continue;
				}
				n++;
			}
		}
		return n;
	}

	/** Was im aktuellen Abschnitt noch gebaut werden muss (Block-Id -> Anzahl), schaut in der Welt nach. */
	private Map<String, Long> nochZuBauen(Minecraft mc) {
		return zaehlen(mc, plan, tor, vorne, von, bis, teil);
	}

	/** Was in den Höhen von..bis noch gebaut werden muss (Block-Id -> Anzahl), schaut in der Welt nach. */
	static Map<String, Long> nochZuBauen(Minecraft mc, Bauplan plan, BlockPos tor, Direction vorne, int von, int bis) {
		return nochZuBauen(mc, plan, tor, vorne, von, bis, false);
	}

	/** Wie oben; nurMauer = nur die Mauer mit Türmen zählen (Bauplan.mauerRing). mc = null: nicht in der Welt nachsehen. */
	static Map<String, Long> nochZuBauen(Minecraft mc, Bauplan plan, BlockPos tor, Direction vorne, int von, int bis, boolean nurMauer) {
		return zaehlen(mc, plan, tor, vorne, von, bis, nurMauer ? MAUER : SOCKEL);
	}

	/** Was an den Innengebäuden (alles innerhalb der Mauer, vom Sockel bis ganz oben) noch gebaut werden muss. mc = null: alles. */
	static Map<String, Long> nochInnen(Minecraft mc, Bauplan plan, BlockPos tor, Direction vorne) {
		return zaehlen(mc, plan, tor, vorne, plan.sockel, plan.h - 1, INNEN);
	}

	/** Gehört die Plan-Stelle x, z zu diesem Teil? Sockel: alles, Mauer: der Mauer-Ring, Innen: alles innerhalb der Mauer. */
	static boolean gehoert(int teil, int x, int z) {
		return teil == SOCKEL || Bauplan.mauerRing(x, z) == (teil == MAUER);
	}

	private boolean gehoert(int x, int z) {
		return gehoert(teil, x, z);
	}

	/** teil: SOCKEL = alles, MAUER = nur die Mauer mit Türmen, INNEN = nur die Innengebäude (alles ohne die Mauer). */
	private static Map<String, Long> zaehlen(Minecraft mc, Bauplan plan, BlockPos tor, Direction vorne, int von, int bis, int teil) {
		boolean merken = teil == MAUER; // nur bei der Mauer merkt er sich, was steht (auch wenn es weit weg ist)
		long[] n = new long[plan.ids.length];
		if (merken && mc != null) {
			Mauerstand.fuerBurg(tor, plan); // was weit weg (nicht geladen) ist: der zuletzt gesehene Stand
		}
		for (int yy = von; yy <= bis; yy++) {
			for (int z = 0; z < plan.l; z++) {
				for (int x = 0; x < plan.w; x++) {
					int i = plan.index(x, yy, z);
					if (!plan.setzbar(i) || !gehoert(teil, x, z)) {
						continue;
					}
					if (mc == null) {
						n[i]++;
						continue;
					}
					int[] w = Burgvorschau.welt(tor, vorne, x + Bauplan.VERSATZ, z + Bauplan.VERSATZ);
					if (!stehtSchon(mc, plan, tor, x, yy, z, w, i, merken)) {
						n[i]++;
					}
				}
			}
		}
		if (merken && mc != null) {
			Mauerstand.speichern();
		}
		List<Integer> reihe = new ArrayList<>();
		for (int i = 0; i < n.length; i++) {
			if (n[i] > 0) {
				reihe.add(i);
			}
		}
		reihe.sort((a, b) -> Long.compare(n[b], n[a])); // die meisten zuerst
		Map<String, Long> m = new LinkedHashMap<>();
		for (int i : reihe) {
			m.put(plan.ids[i], n[i]);
		}
		return m;
	}

	/**
	 * Steht an der Bauplan-Stelle schon der richtige Block? Ist der Teil gerade geladen, wird nachgesehen (und bei der Mauer
	 * gemerkt), sonst gilt bei der Mauer der zuletzt gesehene Stand und sonst "fehlt noch".
	 */
	private static boolean stehtSchon(Minecraft mc, Bauplan plan, BlockPos tor, int x, int yy, int z, int[] w, int i, boolean merken) {
		if (mc.level.hasChunk(w[0] >> 4, w[1] >> 4)) {
			boolean richtig = mc.level.getBlockState(new BlockPos(w[0], tor.getY() + yy, w[1])).is(plan.zustaende[i].getBlock());
			if (merken) {
				Mauerstand.merken(x, yy, z, richtig);
			}
			return richtig;
		}
		return merken && Mauerstand.steht(x, yy, z);
	}

	/**
	 * Ausweichen nach dem Hängen: springen, dann ein Stück zurück zu einer freien Stelle gehen und mit derselben Sorte
	 * neu ansetzen. Beim 1. Mal 3-4 Blöcke (höchstens 6 Sekunden), beim 2. Mal 6-8 Blöcke (höchstens 10 Sekunden).
	 */
	private void ausweichen(Minecraft mc, LocalPlayer p) {
		ausweichTicks++;
		boolean springen = ausweichTicks <= 4 || (ausweichTicks >= 40 && ausweichTicks <= 44);
		mc.options.keyJump.setDown(springen);
		if (ausweichTicks == 8) {
			BlockPos ziel = ausweichZiel(mc, p, ausweichWeit);
			if (ziel != null) {
				BaritoneRahmen.befehl("goto " + ziel.getX() + " " + ziel.getY() + " " + ziel.getZ());
			} else { // keine freie Stelle gefunden: einfach rückwärts (weg von da, wo er hinschaut)
				double w = Math.toRadians(p.getYRot() + 90 + 180);
				BaritoneRahmen.befehl("goto " + (p.getBlockX() + (int) Math.round(Math.cos(w) * ausweichWeit)) + " "
						+ (p.getBlockZ() + (int) Math.round(Math.sin(w) * ausweichWeit)));
			}
		}
		boolean weg = ausweichTicks > 20 && p.position().distanceTo(ausweichStart) >= ausweichWeit - 1;
		if (ausweichTicks < (ausweichWeit > 4 ? 200 : 120) && !weg) {
			return;
		}
		mc.options.keyJump.setDown(false);
		BaritoneRahmen.befehl("stop");
		ausweichTicks = -1;
		gruppeNachlegen(mc, p);
		if (!passStarten()) {
			stoppen(mc, "Baritone hat den Bauplan nicht angenommen.");
			return;
		}
		baut = true;
		aufpassTicks = 0;
		stillstand = 0;
		letzterRest = rest(mc);
		letztePos = p.position();
		anker = p.position();
		warte = 40;
	}

	/**
	 * Eine freie Stelle etwa "weit" Blöcke entfernt, auf der er stehen kann (Boden fest, Füße und Kopf frei).
	 * Zuerst rückwärts (weg von da, wo er hinschaut), dann schräg nach hinten, zur Seite, und erst zuletzt nach vorne.
	 */
	private BlockPos ausweichZiel(Minecraft mc, LocalPlayer p, int weit) {
		BlockPos hier = p.blockPosition();
		// Richtung 0..7 in 45°-Schritten (0 = +x); "hinten" ist gegenüber der Blickrichtung
		double blick = Math.toDegrees(Math.atan2(Math.cos(Math.toRadians(p.getYRot())), -Math.sin(Math.toRadians(p.getYRot()))));
		int hinten = Math.floorMod((int) Math.round(blick / 45.0) + 4, 8);
		int[] reihe = { 0, 1, -1, 2, -2, 3, -3, 4 };
		for (int abstand = weit; abstand >= Math.max(3, weit - 2); abstand--) {
			for (int k : reihe) {
				double w = Math.floorMod(hinten + k, 8) * Math.PI / 4;
				int dx = (int) Math.round(Math.cos(w) * abstand), dz = (int) Math.round(Math.sin(w) * abstand);
				for (int dy : new int[] { 0, 1, -1, 2, -2 }) {
					BlockPos f = hier.offset(dx, dy, dz);
					if (mc.level.getBlockState(f).isAir() && mc.level.getBlockState(f.above()).isAir()
							&& !mc.level.getBlockState(f.below()).getCollisionShape(mc.level, f.below()).isEmpty()) {
						return f;
					}
				}
			}
		}
		return null;
	}

	/**
	 * Alle 5 Sekunden: hat er einen Block gesetzt? Wenn nicht, schaut er, ob er wirklich irgendwo hinläuft oder nur auf
	 * der Stelle hin und her zittert (bleibt in 3 Blöcken um die Stelle, wo er zuletzt etwas gesetzt hat).
	 * Zittern: nach 15 Sekunden ohne Block ausweichen. Läuft er wirklich, bekommt er bis zu 40 Sekunden.
	 * 1. Mal: springen, 3-4 Blöcke zurück, neu ansetzen. 2. Mal: springen, 6-8 Blöcke zurück, neu ansetzen.
	 * Klappt es dann immer noch nicht: diese Sorte erst mal lassen (kommt in der nächsten Runde nochmal dran).
	 */
	private void aufpassen(Minecraft mc) {
		if (++aufpassTicks % 100 != 0) {
			return;
		}
		LocalPlayer p = mc.player;
		int rest = rest(mc);
		Vec3 pos = p.position();
		letztePos = pos;
		if (anker == null) {
			anker = pos;
		}
		if (rest < letzterRest) {
			letzterRest = rest;
			stillstand = 0;
			ausweichVersuche = 0; // es geht wieder: beim nächsten Hängen fängt er wieder mit kurzem Ausweichen an
			anker = pos;
			fortschrittInRunde = true;
			fortschrittImFeld = true;
			return;
		}
		stillstand++;
		boolean zittert = pos.distanceTo(anker) < 3.0;
		if (!zittert) {
			anker = pos; // ist woanders hingelaufen: ab hier neu schauen
		}
		boolean abbauen = mc.gameMode != null && mc.gameMode.isDestroying();
		if (zittert ? stillstand < 3 : (stillstand < 8 || abbauen && stillstand < 12)) {
			return; // gleich setzt er was, oder er ist unterwegs zur nächsten Stelle
		}
		BaritoneRahmen.befehl("stop");
		this.baut = false;
		if (ausweichVersuche < 2) {
			// springen, ein Stück zurückgehen und mit derselben Sorte neu ansetzen (beim 2. Mal weiter weg)
			ausweichVersuche++;
			ausweichWeit = ausweichVersuche == 1 ? 4 : 8;
			ausweichTicks = 0;
			ausweichStart = pos;
			System.out.println("[Tittow Panel] Bauen: hängt bei " + gruppeNamen() + " in Höhe " + y
					+ " (noch " + rest + (zittert ? ", zittert auf der Stelle" : "") + "), springt, geht " + ausweichWeit
					+ " Blöcke zurück und setzt neu an");
			return;
		}
		ausweichVersuche = 0;
		sorteNr = gruppeEnde;
		geholt.clear();
		warte = 10;
		System.out.println("[Tittow Panel] Bauen: hängt bei " + gruppeNamen() + " in Höhe " + y
				+ " (noch " + rest + "), nimmt die nächsten Sorten");
		// der Rest dieser Sorte bleibt im Inventar (im nächsten Feld braucht er sie wieder); ist es zu voll, legt er vor dem Holen ab
	}

	// ---- Fortschritt im Chat ------------------------------------------------------------------------

	/** Beim Losbauen: merken, wie viel schon steht, und gleich einmal den Stand melden. */
	private void fortschrittStarten(Minecraft mc, LocalPlayer p) {
		gesamt = teilBau ? summe(zaehlen(null, plan, tor, vorne, von, bis, teil)) : 0;
		if (!teilBau) {
			for (long n : plan.material(von, bis).values()) {
				gesamt += n;
			}
		}
		fertigBeimStart = gesamt - summe(nochZuBauen(mc));
		startZeit = System.currentTimeMillis();
		naechsteMeldung = startZeit + MELDUNG_ALLE;
		chat(p, "§e" + teilName + ": " + prozent(fertigBeimStart) + " % geschafft§r – die Restzeit kommt in 5 Minuten.");
	}

	/** Alle 5 Minuten: Prozent fertig und wie lange es (bei dem bisherigen Tempo) noch dauert. */
	private void fortschrittMelden(Minecraft mc, LocalPlayer p) {
		long jetzt = System.currentTimeMillis();
		naechsteMeldung = jetzt + MELDUNG_ALLE;
		long noch = offenGesamt(mc);
		long fertig = gesamt - noch;
		long gebaut = fertig - fertigBeimStart;
		String restzeit;
		if (noch == 0) {
			restzeit = "gleich fertig";
		} else if (gebaut <= 0) {
			restzeit = "Restzeit wird noch berechnet";
		} else {
			double msJeBlock = (double) (jetzt - startZeit) / gebaut;
			restzeit = "braucht noch " + dauer((long) (msJeBlock * noch));
		}
		chat(p, "§e" + teilName + ": " + prozent(fertig) + " % geschafft§r – " + restzeit + ".");
	}

	private int prozent(long fertig) {
		return gesamt <= 0 ? 100 : (int) Math.floor(100.0 * fertig / gesamt);
	}

	private static long summe(Map<String, Long> m) {
		long s = 0;
		for (long n : m.values()) {
			s += n;
		}
		return s;
	}

	private static String zahl(long n) {
		return String.format(Locale.GERMANY, "%,d", n);
	}

	/** z. B. "1 Std. 20 Min." oder "35 Min." */
	private static String dauer(long ms) {
		long min = Math.max(1, Math.round(ms / 60000.0));
		return min >= 60 ? (min / 60) + " Stunden " + (min % 60) + " Minuten" : min + " Minuten";
	}

	/** Wie viele Blöcke in der aktuellen Schicht (alle Sorten) noch fehlen. */
	private int schichtRest(Minecraft mc) {
		if (teilBau && turm >= 0) {
			return feldRest(mc, y, turm); // am Turm zählt nur dieser eine Turm
		}
		if (teilBau) { // innen nur die Gruppe, die gerade dran ist
			int n = 0;
			for (int nr = feldAnfang(); nr < feldEnde(); nr++) {
				n += feldRest(mc, y, nr);
			}
			return n;
		}
		return fehlen(mc, -1, null);
	}

	private void abschnittFertig(Minecraft mc) {
		if (teilBau) {
			long offen = feldOffen != null ? offenGesamt(mc) : summe(nochZuBauen(mc));
			Erdspur.aufraeumen(mc.level);
			if (teil == INNEN) {
				einstellungen.burgInnen = offen > 0; // fehlt noch etwas, heißt der Knopf weiter „Innen weiter“
			} else {
				einstellungen.burgBauen = offen > 0; // fehlt noch etwas, heißt der Knopf weiter „Mauer weiter“
			}
			einstellungen.burgBauSchicht = 0;
			einstellungen.speichern();
			stoppen(mc, offen > 0
					? "§e" + (teil == INNEN ? "Die Innengebäude stehen" : "Die Mauer steht") + " bis auf " + zahl(offen) + " Blöcke.§r "
							+ weiterKnopf() + " versucht den Rest nochmal."
					: teil == INNEN ? "§aDie Innengebäude sind fertig gebaut!§r" : "§aDie Mauer mit Türmen ist fertig gebaut!§r");
			if (mc.player != null) {
				falscheUebersicht(mc, mc.player);
			}
			return;
		}
		int nr = einstellungen.burgBauAbschnitt;
		einstellungen.burgBauAbschnitt = nr + 1;
		einstellungen.burgBauSchicht = 0;
		einstellungen.burgBauen = false; // erst mal nur der Sockel: danach ist Schluss
		einstellungen.speichern();
		stoppen(mc, "§aDer Sockel ist fertig gebaut!§r");
	}

	private void einstellungenZurueck() {
		BaritoneRahmen.einstellung("allowBreak", true);
		BaritoneRahmen.einstellung("allowPlace", true);
		if (altWegwerf != null) {
			BaritoneRahmen.einstellung("acceptableThrowawayItems", altWegwerf);
			altWegwerf = null;
		}
		for (Map.Entry<String, Object> e : alteZeiten.entrySet()) {
			BaritoneRahmen.einstellung(e.getKey(), e.getValue());
		}
		alteZeiten.clear();
	}

	private static void chat(LocalPlayer p, String text) {
		p.sendSystemMessage(Component.literal("§d[Burg]§r " + text));
	}
}
