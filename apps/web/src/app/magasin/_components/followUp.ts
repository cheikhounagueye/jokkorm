import type { Gesture } from "@/lib/api";

/**
 * Mise en forme du suivi du magasin (étude du 26 novembre 2026, lot S1), partagée par l'écran
 * « Suivi du magasin » et le téléphone (/terrain) : les mêmes mots des deux côtés.
 */

/** « DKR/SALLE-A/T04/3/06 » → « SALLE-A · T04 · 3 · 06 » (le site est implicite). */
export function shortPath(path: string | null | undefined): string {
  if (!path) return "";
  const parts = path.split("/").filter(Boolean);
  return (parts.length > 1 ? parts.slice(1) : parts).join(" · ");
}

export function boxName(label: string | null | undefined, barcode: string | null | undefined): string {
  return (label && label.trim()) || barcode || "Boîte";
}

const sameDay = (a: Date, b: Date) =>
  a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth() && a.getDate() === b.getDate();

const hhmm = (d: Date) => d.toLocaleTimeString("fr-FR", { hour: "2-digit", minute: "2-digit" });

/** « auj. 10:26 », « hier 14:03 », « 22 nov. 09:15 ». */
export function when(iso: string | null | undefined): string {
  if (!iso) return "—";
  const d = new Date(iso);
  const now = new Date();
  const yesterday = new Date(now);
  yesterday.setDate(now.getDate() - 1);
  if (sameDay(d, now)) return `auj. ${hhmm(d)}`;
  if (sameDay(d, yesterday)) return `hier ${hhmm(d)}`;
  return `${d.toLocaleDateString("fr-FR", { day: "numeric", month: "short" })} ${hhmm(d)}`;
}

/** Jours entiers écoulés depuis {@code iso} (0 = aujourd'hui). */
export function daysSince(iso: string | null | undefined): number {
  if (!iso) return 0;
  return Math.max(0, Math.floor((Date.now() - new Date(iso).getTime()) / 86_400_000));
}

export function day(iso: string | null | undefined): string {
  return iso ? new Date(iso).toLocaleDateString("fr-FR", { day: "numeric", month: "long" }) : "—";
}

const files = (n: number) => `${n} dossier${n > 1 ? "s" : ""}`;

/** Où le geste a mené la boîte, ou ce qu'il a changé : la colonne « détail » du journal. */
export function gestureDetail(g: Gesture): string {
  switch (g.kind) {
    case "RECEIVED": return "→ zone tampon";
    case "PLACED": return `→ ${shortPath(g.toPath)}`;
    case "MOVED": return `${shortPath(g.fromPath)} → ${shortPath(g.toPath)}`;
    case "REMOVED": return `${shortPath(g.fromPath)} → zone tampon`;
    case "FORMAT_CHANGED": return g.detail ?? "";
    case "FILLED": return `${files(g.recordCount)}${g.toPath ? ` · ${shortPath(g.toPath)}` : " · en zone tampon"}`;
    case "TRANSFERRED_IN": return `${files(g.recordCount)} venus de ${g.detail ?? "une autre boîte"}`;
    case "TRANSFERRED_OUT": return `${files(g.recordCount)} partis vers ${g.detail ?? "une autre boîte"}`;
    case "LOAN_REQUESTED":
    case "LOAN_OUT":
    case "LOAN_RETURNED":
    case "LOAN_CANCELLED": return g.detail ? `Emprunteur : ${g.detail}` : "";
    case "CREATED": return g.detail ? `Lot « ${g.detail} »` : "";
    case "BATCH_PRINTED": return g.detail ?? "";
    case "UNTRACED": return `${files(g.recordCount)} déjà dans la boîte, sans geste enregistré (données reprises)`;
  }
}

/** Les cotes d'un geste de mise en boîte, pour l'infobulle. */
export function gestureCotes(g: Gesture): string {
  if (g.cotes.length === 0) return "";
  return g.cotes.join(", ") + (g.recordCount > g.cotes.length ? ` … (${g.recordCount})` : "");
}
