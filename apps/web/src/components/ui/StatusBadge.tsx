"use client";

import type {
  AccessRequestStatus,
  BatchStatus,
  BoxStage,
  ContainerState,
  GestureKind,
  LoanStatus,
  RequestType,
} from "@/lib/api";
import { Icons, type IconName } from "@/lib/icons";
import { Badge } from "./Badge";
import type { Tone } from "./IconTile";

type BadgeTone = "neutral" | "brand" | "success" | "warning" | "danger" | "info";
type Meta = { label: string; tone: BadgeTone; icon: IconName };

/** Source unique des libellés/couleurs de statut — ne pas redéfinir dans les pages. */
export const ACCESS_STATUS: Record<AccessRequestStatus, Meta> = {
  DRAFT:     { label: "Brouillon", tone: "neutral", icon: "edit" },
  SUBMITTED: { label: "Soumise",   tone: "info",    icon: "inbox" },
  QUALIFIED: { label: "Qualifiée", tone: "warning", icon: "qualify" },
  APPROVED:  { label: "Approuvée", tone: "success", icon: "approve" },
  FULFILLED: { label: "Exécutée",  tone: "brand",   icon: "fulfill" },
  COMPLETED: { label: "Clôturée",  tone: "neutral", icon: "success" },
  REJECTED:  { label: "Rejetée",   tone: "danger",  icon: "error" },
  CANCELLED: { label: "Annulée",   tone: "neutral", icon: "blocked" },
};

export const CONTAINER_STATE: Record<ContainerState, Meta> = {
  EMPTY:     { label: "Vide",     tone: "neutral", icon: "box" },
  OPEN:      { label: "Active",   tone: "success", icon: "box" },
  SEALED:    { label: "Scellée",  tone: "warning", icon: "locked" },
  DESTROYED: { label: "Détruite", tone: "danger",  icon: "destroy" },
};

/**
 * Où en est une boîte (étude du 26 novembre 2026, T1) : les mêmes mots au suivi du magasin, sur le
 * téléphone et dans la salle d'archives.
 */
export const BOX_STAGE: Record<BoxStage, Meta & { plural: string }> = {
  LABELLED:       { label: "Étiquetée",         plural: "Étiquetées",         tone: "neutral", icon: "label" },
  IN_PREPARATION: { label: "En préparation",    plural: "En préparation",     tone: "info",    icon: "conditioning" },
  ARRIVED:        { label: "Arrivée, à ranger", plural: "Arrivées, à ranger", tone: "warning", icon: "arrival" },
  SHELVED:        { label: "Rangée",            plural: "Rangées",            tone: "success", icon: "position" },
  ON_LOAN:        { label: "En prêt",           plural: "En prêt",            tone: "brand",   icon: "loans" },
  REMOVED:        { label: "Retirée",           plural: "Retirées",           tone: "warning", icon: "takeOff" },
  DESTROYED:      { label: "Détruite",          plural: "Détruites",          tone: "danger",  icon: "destroy" },
};

/** Ordre du parcours : entrées, rangées, sorties. */
export const BOX_STAGE_ORDER: BoxStage[] =
  ["LABELLED", "IN_PREPARATION", "ARRIVED", "SHELVED", "ON_LOAN", "REMOVED", "DESTROYED"];

/** Les gestes du journal, dits comme sur le terrain. */
export const GESTURE: Record<GestureKind, { label: string; icon: IconName; tone: Tone }> = {
  CREATED:         { label: "Créée",                        icon: "add",          tone: "slate" },
  BATCH_PRINTED:   { label: "Étiquettes du lot imprimées",  icon: "print",        tone: "slate" },
  RECEIVED:        { label: "Arrivée pointée",              icon: "arrival",      tone: "info" },
  PLACED:          { label: "Rangée",                       icon: "position",     tone: "success" },
  MOVED:           { label: "Déplacée",                     icon: "position",     tone: "success" },
  REMOVED:         { label: "Retirée de sa tablette",       icon: "takeOff",      tone: "warning" },
  FORMAT_CHANGED:  { label: "Format corrigé",               icon: "boxFormats",   tone: "slate" },
  FILLED:          { label: "Dossiers mis en boîte",        icon: "conditioning", tone: "kraft" },
  TRANSFERRED_IN:  { label: "Dossiers transférés ici",      icon: "conditioning", tone: "kraft" },
  TRANSFERRED_OUT: { label: "Dossiers transférés ailleurs", icon: "conditioning", tone: "kraft" },
  LOAN_REQUESTED:  { label: "Prêt demandé",                 icon: "pending",      tone: "brand" },
  LOAN_OUT:        { label: "Sortie en prêt",               icon: "loans",        tone: "brand" },
  LOAN_RETURNED:   { label: "Retour de prêt",               icon: "returned",     tone: "success" },
  LOAN_CANCELLED:  { label: "Prêt annulé",                  icon: "blocked",      tone: "slate" },
  UNTRACED:        { label: "Dossiers entrés sans trace",   icon: "info",         tone: "slate" },
};

export const BATCH_STATUS: Record<BatchStatus, Meta> = {
  CREATED:        { label: "Créé",     tone: "info",    icon: "add" },
  PRINTED:        { label: "Imprimé",  tone: "warning", icon: "print" },
  FULLY_DEPLOYED: { label: "Déployé",  tone: "success", icon: "success" },
  ARCHIVED:       { label: "Archivé",  tone: "neutral", icon: "archives" },
};

export const LOAN_STATUS: Record<LoanStatus, Meta> = {
  REQUESTED: { label: "Demandé",   tone: "info",    icon: "pending" },
  OUT:       { label: "Sorti",     tone: "brand",   icon: "loans" },
  OVERDUE:   { label: "En retard", tone: "danger",  icon: "alert" },
  RETURNED:  { label: "Retourné",  tone: "success", icon: "returned" },
  CANCELLED: { label: "Annulé",    tone: "neutral", icon: "blocked" },
};

export const REQUEST_TYPE: Record<RequestType, { label: string; short: string; icon: IconName; tone: Tone }> = {
  BORROW_BOX:       { label: "Prêt de la boîte entière", short: "Prêt boîte",   icon: "borrow",   tone: "brand" },
  EXTRACT_PIECES:   { label: "Extraction de pièces",     short: "Extraction",   icon: "extract",  tone: "info" },
  DIGITIZE_EXTRACT: { label: "Numérisation d'extraits",  short: "Numérisation", icon: "digitize", tone: "violet" },
};

export function StatusBadge({ meta, size }: { meta: Meta; size?: "sm" | "md" }) {
  const IconCmp = Icons[meta.icon];
  return (
    <Badge tone={meta.tone} size={size} icon={<IconCmp size={size === "sm" ? 11 : 12} weight="bold" />}>
      {meta.label}
    </Badge>
  );
}
