"use client";

import { useInfiniteQuery, useQuery } from "@tanstack/react-query";
import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { Suspense, useCallback, useEffect, useMemo, useState } from "react";
import { createPortal } from "react-dom";
import {
  Alert, BOX_STAGE, BOX_STAGE_ORDER, Button, Card, CardHeader, EmptyState, GESTURE, IconTile, PageHeader,
  Segmented, StatusBadge,
} from "@/components/ui";
import {
  getBoxFollowUp, getCurrentActor, getFollowUp, getJournal, getStageBoxes, listPendingConditioning,
  type BoxSort, type BoxStage, type FollowUpPending, type Gesture, type GestureKind,
} from "@/lib/api";
import { Icons } from "@/lib/icons";
import { boxName, day, daysSince, gestureCotes, gestureDetail, shortPath, when } from "../_components/followUp";

/**
 * Suivi du magasin (étude du 26 novembre 2026, lot S1) : où en sont les boîtes, ce qui reste à
 * terminer, qui a fait quoi. Lecture seule : tout vient de ce qui est déjà enregistré.
 */
export default function SuiviPage() {
  return (
    <Suspense fallback={null}>
      <Suivi />
    </Suspense>
  );
}

type Period = "today" | "7d" | "30d";
type Who = "all" | "me";
type GestureFilter = "all" | "arrival" | "shelf" | "fill" | "loan";

const GESTURE_FILTER: Record<GestureFilter, { label: string; kinds: GestureKind[] | null }> = {
  all: { label: "Tous les gestes", kinds: null },
  arrival: { label: "Arrivées", kinds: ["RECEIVED"] },
  shelf: { label: "Rangements et retraits", kinds: ["PLACED", "MOVED", "REMOVED"] },
  fill: { label: "Mises en boîte", kinds: ["FILLED", "TRANSFERRED_IN", "TRANSFERRED_OUT"] },
  loan: { label: "Prêts", kinds: ["LOAN_REQUESTED", "LOAN_OUT", "LOAN_RETURNED", "LOAN_CANCELLED"] },
};

function sinceOf(period: Period): Date {
  const d = new Date();
  if (period === "today") { d.setHours(0, 0, 0, 0); return d; }
  d.setDate(d.getDate() - (period === "7d" ? 7 : 30));
  return d;
}

function Suivi() {
  const params = useSearchParams();
  const [openBox, setOpenBox] = useState<string | null>(() => params.get("box"));
  const [me, setMe] = useState("");
  const [stageFilter, setStageFilter] = useState<BoxStage | null>(null);
  const [pendingWho, setPendingWho] = useState<Who>("all");
  const [pendingSort, setPendingSort] = useState<SortState>(null);
  const [pendingSearch, setPendingSearch] = useState("");
  const [period, setPeriod] = useState<Period>("today");
  const [journalWho, setJournalWho] = useState<Who>("all");
  const [gestureFilter, setGestureFilter] = useState<GestureFilter>("all");
  const [search, setSearch] = useState("");

  useEffect(() => setMe(getCurrentActor()), []);

  const followUp = useQuery({ queryKey: ["follow-up"], queryFn: getFollowUp, refetchInterval: 30_000 });
  const toCondition = useQuery({ queryKey: ["conditioning-pending", "count"], queryFn: () => listPendingConditioning(0, 1) });
  const journal = useQuery({
    queryKey: ["journal", period, journalWho, me],
    queryFn: () => getJournal(sinceOf(period), journalWho === "me" ? me : null, 1000),
    refetchInterval: 30_000,
  });

  const select = useCallback((id: string | null) => {
    setOpenBox(id);
    const url = new URL(window.location.href);
    if (id) url.searchParams.set("box", id); else url.searchParams.delete("box");
    window.history.replaceState(null, "", url.toString());
  }, []);

  const data = followUp.data;
  const counts = useMemo(() => new Map(data?.stages.map((s) => [s.stage, s]) ?? []), [data]);

  // « À terminer » tient en une liste (300 au plus) : recherche et tri sur place.
  const pending = useMemo(() => {
    const q = pendingSearch.trim().toLowerCase();
    const rows = (data?.toFinish ?? [])
      .filter((p) => pendingWho === "all" || p.box.by === me)
      .filter((p) => !q || searchText(p).includes(q));
    return pendingSort ? [...rows].sort(comparePending(pendingSort)) : rows;
  }, [data, pendingWho, me, pendingSearch, pendingSort]);

  const gestures = useMemo(() => {
    const kinds = GESTURE_FILTER[gestureFilter].kinds;
    const q = search.trim().toLowerCase();
    return (journal.data ?? [])
      .filter((g) => !kinds || kinds.includes(g.kind))
      .filter((g) => !q || `${g.label ?? ""} ${g.barcode ?? ""} ${g.actor ?? ""} ${g.cotes.join(" ")}`.toLowerCase().includes(q));
  }, [journal.data, gestureFilter, search]);

  return (
    <section className="fade-up">
      <PageHeader
        icon="history"
        tone="kraft"
        title="Suivi du magasin"
        subtitle="Où en sont les boîtes, ce qui reste à terminer, et qui a fait quoi, sur le téléphone comme à l'écran."
        crumbs={[{ label: "Gestion" }, { label: "Suivi du magasin" }]}
        actions={
          <Button variant="secondary" icon={<Icons.refresh size={15} />}
            onClick={() => { void followUp.refetch(); void journal.refetch(); }}>Actualiser</Button>
        }
      />

      {followUp.isError && <Alert tone="danger" title="Suivi indisponible">{(followUp.error as Error).message}</Alert>}

      {/* Le parcours en compteurs */}
      <h2 style={sectionTitle}>Le parcours{data ? ` · ${data.total} boîtes` : ""}</h2>
      <div style={{ display: "grid", gridTemplateColumns: "repeat(auto-fill, minmax(190px, 1fr))", gap: 10, marginBottom: 24 }}>
        <Link href="/magasin/conditionner" style={{ textDecoration: "none", color: "inherit" }}>
          <StageTile icon="conditioning" tone="kraft" label="Dossiers à conditionner" value={toCondition.data?.total}
            note="pas encore en boîte" />
        </Link>
        {BOX_STAGE_ORDER.map((stage) => {
          const c = counts.get(stage);
          const meta = BOX_STAGE[stage];
          const late = c?.overdue ?? 0;
          const note = late > 0
            ? stage === "ON_LOAN" ? `dont ${late} en retard` : `dont ${late} depuis plus de ${data?.thresholdDays} j`
            : undefined;
          return (
            <StageTile key={stage} icon={meta.icon} tone={late > 0 ? "warning" : tileTone(meta.tone)} label={meta.plural}
              value={c?.count} note={note} active={stageFilter === stage}
              onClick={() => setStageFilter(stageFilter === stage ? null : stage)} />
          );
        })}
      </div>

      {/* Une tuile choisie : ses boîtes ; sinon, ce qui reste à terminer */}
      {stageFilter ? (
        <StageBoxes key={stageFilter} stage={stageFilter} onClose={() => setStageFilter(null)} onOpen={select} />
      ) : (
      <Card padding={0} style={{ overflow: "hidden", marginBottom: 24 }}>
        <div style={{ padding: "16px 18px 12px" }}>
          <CardHeader
            title={`À terminer${data ? ` · ${data.toFinish.length}${data.truncated ? "+" : ""}` : ""}`}
            subtitle={`Boîtes arrivées, en préparation ou retirées, et prêts en retard. ${pendingSort
              ? sortPhrase("ARRIVED", pendingSort) : "La plus ancienne en haut."} Toucher une tuile montre ses boîtes ; toucher un titre de colonne trie.`}
            action={
              <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
                <input value={pendingSearch} onChange={(e) => setPendingSearch(e.target.value)}
                  placeholder="Boîte, code, adresse, personne…" aria-label="Chercher dans les boîtes à terminer"
                  style={{ ...selectStyle, minWidth: 220 }} />
                <Segmented<Who> value={pendingWho} onChange={setPendingWho}
                  options={[{ value: "all", label: "Tout le monde" }, { value: "me", label: "Mes gestes" }]} />
              </div>
            }
          />
        </div>
        {followUp.isLoading && <p style={muted}>Chargement…</p>}
        {data && pending.length === 0 && (
          <EmptyState icon={<Icons.success size={30} />} title="Rien à terminer"
            description={pendingWho === "me" || pendingSearch.trim() ? "Aucune boîte avec ce filtre." : "Toutes les boîtes sont à leur place."} />
        )}
        {pending.length > 0 && (
          <table>
            <thead>
              <SortHeader sort={pendingSort} onSort={setPendingSort} sortableState sinceLabel="Depuis" />
            </thead>
            <tbody>
              {pending.map((p) => <PendingRow key={p.box.id} p={p} onOpen={() => select(p.box.id)} />)}
            </tbody>
          </table>
        )}
      </Card>
      )}

      {/* Journal des gestes */}
      <Card padding={0} style={{ overflow: "hidden" }}>
        <div style={{ padding: "16px 18px 12px" }}>
          <CardHeader
            title={`Journal des gestes${journal.data ? ` · ${gestures.length}` : ""}`}
            subtitle="Lu dans la chaîne d'audit et le journal des mouvements : rien ne s'y efface."
            action={
              <Button size="sm" variant="secondary" icon={<Icons.download size={14} />}
                disabled={gestures.length === 0} onClick={() => exportCsv(gestures, period)}>Exporter</Button>
            }
          />
          <div style={{ display: "flex", gap: 10, flexWrap: "wrap", alignItems: "center", marginTop: 12 }}>
            <Segmented<Period> value={period} onChange={setPeriod}
              options={[{ value: "today", label: "Aujourd'hui" }, { value: "7d", label: "7 jours" }, { value: "30d", label: "30 jours" }]} />
            <Segmented<Who> value={journalWho} onChange={setJournalWho}
              options={[{ value: "all", label: "Tout le monde" }, { value: "me", label: me ? `Moi (${me})` : "Moi" }]} />
            <select value={gestureFilter} onChange={(e) => setGestureFilter(e.target.value as GestureFilter)}
              aria-label="Type de geste" style={selectStyle}>
              {(Object.keys(GESTURE_FILTER) as GestureFilter[]).map((k) => <option key={k} value={k}>{GESTURE_FILTER[k].label}</option>)}
            </select>
            <input value={search} onChange={(e) => setSearch(e.target.value)} placeholder="Boîte, code, cote, personne…"
              aria-label="Chercher dans le journal" style={{ ...selectStyle, minWidth: 220, flex: "0 1 260px" }} />
          </div>
        </div>
        {journal.isLoading && <p style={muted}>Chargement…</p>}
        {journal.data && gestures.length === 0 && (
          <EmptyState icon={<Icons.history size={30} />} title="Aucun geste"
            description="Aucun geste sur cette période avec ces filtres." />
        )}
        {gestures.length > 0 && (
          <table>
            <thead>
              <tr><th>Quand</th><th>Geste</th><th>Boîte</th><th>Détail</th><th>Par</th></tr>
            </thead>
            <tbody>
              {gestures.map((g, i) => <GestureRow key={i} g={g} onOpen={g.containerId ? () => select(g.containerId) : undefined} />)}
            </tbody>
          </table>
        )}
      </Card>

      {openBox && <BoxPanel id={openBox} onClose={() => select(null)} />}
    </section>
  );
}

function tileTone(tone: string) {
  return (tone === "neutral" ? "slate" : tone) as "slate" | "brand" | "success" | "warning" | "danger" | "info";
}

function StageTile({ icon, tone, label, value, note, active, onClick }: {
  icon: Parameters<typeof IconTile>[0]["name"]; tone: Parameters<typeof IconTile>[0]["tone"]; label: string;
  value: number | undefined; note?: string; active?: boolean; onClick?: () => void;
}) {
  const body = (
    <div style={{
      display: "flex", alignItems: "center", gap: 12, padding: "12px 14px", borderRadius: "var(--radius-lg)",
      background: active ? "var(--brand-50)" : "var(--surface-card)", height: "100%",
      border: `${active ? 2 : 1}px solid ${active ? "var(--brand-500)" : "var(--border-subtle)"}`, boxShadow: "var(--shadow-sm)",
    }}>
      <IconTile name={icon} tone={tone} size={34} />
      <div style={{ minWidth: 0, textAlign: "left" }}>
        <div style={{ fontSize: 22, fontWeight: 700, lineHeight: 1.1, fontVariantNumeric: "tabular-nums" }}>{value ?? "…"}</div>
        <div style={{ fontSize: 12, color: "var(--text-secondary)", fontWeight: 600 }}>{label}</div>
        {note && <div style={{ fontSize: 11, color: tone === "warning" ? "var(--warning-700)" : "var(--text-tertiary)" }}>{note}</div>}
      </div>
    </div>
  );
  if (!onClick) return body;
  return (
    <button type="button" onClick={onClick} aria-pressed={active} title={active ? "Revenir à « À terminer »" : "Voir ces boîtes"}
      style={{ padding: 0, border: "none", background: "none", cursor: "pointer", font: "inherit", color: "inherit" }}>
      {body}
    </button>
  );
}

/** Ce que montre chaque tuile, et son ordre quand on n'a rien trié. */
const STAGE_LIST: Record<BoxStage, { what: string; order: string; empty: string }> = {
  LABELLED: { what: "Étiquetées, jamais pointées ni remplies : en stock ou chez le service versant.", order: "Par code.", empty: "Aucune boîte seulement étiquetée." },
  IN_PREPARATION: { what: "Des dossiers dedans, arrivée pas encore pointée.", order: "La plus ancienne en haut.", empty: "Aucune boîte en préparation." },
  ARRIVED: { what: "Pointées à l'arrivée, en zone tampon, à ranger.", order: "La plus ancienne en haut.", empty: "Aucune boîte à ranger." },
  SHELVED: { what: "À leur place.", order: "Par adresse.", empty: "Aucune boîte rangée." },
  ON_LOAN: { what: "Sorties en prêt, place gardée.", order: "Par date de retour prévue.", empty: "Aucune boîte en prêt." },
  REMOVED: { what: "Retirées de leur tablette, ni rangées ni pointées depuis.", order: "La plus ancienne en haut.", empty: "Aucune boîte retirée." },
  DESTROYED: { what: "Détruites.", order: "La plus récente en haut.", empty: "Aucune boîte détruite." },
};

/** L'ordre choisi, dit en clair : « Triées par personne, de A à Z. » */
function sortPhrase(stage: BoxStage, sort: NonNullable<SortState>): string {
  const [label, up, down] = {
    BOX: ["boîte", "de A à Z", "de Z à A"],
    STATE: ["état", "dans l'ordre du parcours", "en remontant le parcours"],
    SINCE: stage === "ON_LOAN" ? ["retour prévu", "le plus proche en haut", "le plus lointain en haut"]
      : ["date", "la plus ancienne en haut", "la plus récente en haut"],
    BY: ["personne", "de A à Z", "de Z à A"],
    WHERE: stage === "ON_LOAN" ? ["emprunteur", "de A à Z", "de Z à A"] : ["adresse", "de A à Z", "de Z à A"],
    RECORDS: ["nombre de dossiers", "le moins rempli en haut", "le plus rempli en haut"],
  }[sort.key];
  return `Triées par ${label}, ${sort.desc ? down : up}.`;
}

/** Les boîtes d'une tuile, cherchées et chargées sur le serveur, 50 par 50. */
function StageBoxes({ stage, onClose, onOpen }: { stage: BoxStage; onClose: () => void; onOpen: (id: string) => void }) {
  const [text, setText] = useState("");
  const [q, setQ] = useState("");
  const [sort, setSort] = useState<SortState>(null);
  useEffect(() => {
    const t = setTimeout(() => setQ(text.trim()), 250);
    return () => clearTimeout(t);
  }, [text]);
  const serverSort = sort && sort.key !== "STATE" ? { key: sort.key, desc: sort.desc } : null;
  const list = useInfiniteQuery({
    queryKey: ["stage-boxes", stage, q, serverSort?.key ?? null, serverSort?.desc ?? null],
    queryFn: ({ pageParam }) => getStageBoxes(stage, q, serverSort, pageParam, 50),
    initialPageParam: 0,
    getNextPageParam: (last) => {
      const next = last.offset + last.boxes.length;
      return last.boxes.length > 0 && next < last.total ? next : undefined;
    },
  });
  const boxes = list.data?.pages.flatMap((p) => p.boxes) ?? [];
  const total = list.data?.pages[0]?.total;
  const meta = BOX_STAGE[stage];
  return (
    <Card padding={0} style={{ overflow: "hidden", marginBottom: 24 }}>
      <div style={{ padding: "16px 18px 12px" }}>
        <CardHeader
          title={`${meta.plural}${total !== undefined ? ` · ${total}` : ""}`}
          subtitle={`${STAGE_LIST[stage].what} ${sort ? sortPhrase(stage, sort) : STAGE_LIST[stage].order}`}
          action={
            <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
              <input value={text} onChange={(e) => setText(e.target.value)} placeholder="Boîte, code, adresse, personne…"
                aria-label={`Chercher dans les boîtes ${meta.plural.toLowerCase()}`} style={{ ...selectStyle, minWidth: 240 }} />
              <Button size="sm" variant="ghost" onClick={onClose} icon={<Icons.close size={13} />}>Revenir à « À terminer »</Button>
            </div>
          }
        />
      </div>
      {list.isLoading && <p style={muted}>Chargement…</p>}
      {list.isError && <div style={{ padding: "0 18px 16px" }}><Alert tone="danger" title="Liste indisponible">{(list.error as Error).message}</Alert></div>}
      {list.data && boxes.length === 0 && (
        <EmptyState icon={<Icons.success size={30} />} title={q ? "Aucune boîte trouvée" : STAGE_LIST[stage].empty}
          description={q ? `Rien ne correspond à « ${q} ».` : undefined} />
      )}
      {boxes.length > 0 && (
        <table>
          <thead>
            <SortHeader sort={sort} onSort={setSort} sinceLabel={stage === "ON_LOAN" ? "Retour prévu" : "Depuis"} />
          </thead>
          <tbody>
            {boxes.map((p) => <PendingRow key={p.box.id} p={p} onOpen={() => onOpen(p.box.id)} />)}
          </tbody>
        </table>
      )}
      {list.hasNextPage && (
        <div style={{ padding: "12px 18px", display: "flex", alignItems: "center", gap: 12 }}>
          <Button size="sm" variant="secondary" disabled={list.isFetchingNextPage} onClick={() => void list.fetchNextPage()}>
            {list.isFetchingNextPage ? "Chargement…" : "Afficher 50 de plus"}
          </Button>
          <span style={{ fontSize: 12, color: "var(--text-tertiary)" }}>{boxes.length} sur {total}</span>
        </div>
      )}
    </Card>
  );
}

type SortKey = BoxSort | "STATE";
type SortState = { key: SortKey; desc: boolean } | null;

/**
 * Les titres de colonne d'une liste de boîtes : toucher un titre trie, le toucher encore inverse l'ordre.
 * « État » ne trie que la liste « À terminer » : dans une tuile, toutes les boîtes ont le même.
 */
function SortHeader({ sort, onSort, sortableState = false, sinceLabel }: {
  sort: SortState; onSort: (s: SortState) => void; sortableState?: boolean; sinceLabel: string;
}) {
  const th = (key: SortKey | null, label: string, align: "left" | "right" = "left") => {
    if (!key) return <th style={{ textAlign: align }}>{label}</th>;
    const active = sort?.key === key;
    const next: SortState = active ? { key, desc: !sort!.desc } : { key, desc: false };
    return (
      <th style={{ textAlign: align }} aria-sort={active ? (sort!.desc ? "descending" : "ascending") : "none"}>
        <button type="button" onClick={() => onSort(next)} title={`Trier par ${label.toLowerCase()}`}
          style={{ ...sortButton, justifyContent: align === "right" ? "flex-end" : "flex-start",
            color: active ? "var(--text-primary)" : "inherit" }}>
          {label}
          <span aria-hidden style={{ fontSize: 10, opacity: active ? 1 : 0.35 }}>{active ? (sort!.desc ? "▼" : "▲") : "▲▼"}</span>
        </button>
      </th>
    );
  };
  return (
    <tr>
      {th("BOX", "Boîte")}{th(sortableState ? "STATE" : null, "État")}{th("SINCE", sinceLabel)}{th("BY", "Par")}
      {th("WHERE", "Où")}{th("RECORDS", "Dossiers", "right")}<th>Prochaine action</th>
    </tr>
  );
}

/** Où est la boîte, dit comme dans la colonne « Où ». */
function whereText(b: FollowUpPending["box"]): string {
  return b.stage === "REMOVED" ? `Retirée de ${shortPath(b.fromPath)}`
    : b.stage === "ON_LOAN" ? `Chez ${b.loanBorrower ?? "l'emprunteur"}, retour prévu le ${day(b.loanDue)}`
      + (b.positionPath ? ` · place gardée : ${shortPath(b.positionPath)}` : "")
    : b.stage === "SHELVED" ? shortPath(b.positionPath)
    : b.stage === "LABELLED" ? "Pas encore pointée"
    : b.stage === "DESTROYED" ? "—"
    : "Zone tampon";
}

function searchText(p: FollowUpPending): string {
  const b = p.box;
  return `${b.label ?? ""} ${b.barcode} ${b.by ?? ""} ${whereText(b)} ${b.positionPath ?? ""} ${BOX_STAGE[b.stage].label}`.toLowerCase();
}

/** Tri de la liste « À terminer », sur place ; les valeurs absentes vont à la fin, dans les deux sens. */
function comparePending(sort: NonNullable<SortState>) {
  const collator = new Intl.Collator("fr", { numeric: true, sensitivity: "base" });
  const key = (p: FollowUpPending): string | number | null => {
    const b = p.box;
    switch (sort.key) {
      case "BOX": return boxName(b.label, b.barcode);
      case "STATE": return BOX_STAGE_ORDER.indexOf(b.stage) * 2 + (p.overdue ? 0 : 1);
      case "SINCE": return b.since ? new Date(b.since).getTime() : null;
      case "BY": return b.by;
      case "WHERE": return whereText(b);
      case "RECORDS": return b.recordCount;
    }
  };
  return (x: FollowUpPending, y: FollowUpPending) => {
    const a = key(x);
    const c = key(y);
    if (a === null || c === null) return a === c ? 0 : a === null ? 1 : -1;
    const n = typeof a === "number" && typeof c === "number" ? a - c : collator.compare(String(a), String(c));
    return (sort.desc ? -n : n) || collator.compare(x.box.barcode, y.box.barcode);
  };
}

function PendingRow({ p, onOpen }: { p: FollowUpPending; onOpen: () => void }) {
  const b = p.box;
  const meta = BOX_STAGE[b.stage];
  const where = whereText(b);
  const age = b.stage === "ON_LOAN" ? null : daysSince(b.since);
  return (
    <tr onClick={onOpen} style={{ cursor: "pointer" }}>
      <td>
        <div style={{ fontWeight: 600 }}>{boxName(b.label, b.barcode)}</div>
        <code style={{ fontSize: 12, color: "var(--text-secondary)" }}>{b.barcode}</code>
      </td>
      <td style={{ whiteSpace: "nowrap" }}>
        <StatusBadge meta={meta} size="sm" />
        {p.overdue && <span style={{ marginLeft: 6 }}><StatusBadge meta={{ label: "En retard", tone: "danger", icon: "alert" }} size="sm" /></span>}
      </td>
      <td style={{ whiteSpace: "nowrap" }}>
        {when(b.since)}
        {age !== null && age > 0 && <div style={{ fontSize: 11, color: "var(--text-tertiary)" }}>il y a {age} j</div>}
      </td>
      <td>{b.by ?? <span style={{ color: "var(--text-tertiary)" }}>—</span>}</td>
      <td style={{ color: "var(--text-secondary)" }}>{where}</td>
      <td style={{ textAlign: "right", fontVariantNumeric: "tabular-nums" }}>
        {b.recordCount}
        {b.stage === "ARRIVED" && b.recordCount === 0 && (
          <div style={{ fontSize: 11, color: "var(--warning-700)", whiteSpace: "nowrap" }}>contenu non déclaré</div>
        )}
      </td>
      <td style={{ maxWidth: 300 }}>{p.nextAction ?? <span style={{ color: "var(--text-tertiary)" }}>Rien</span>}</td>
    </tr>
  );
}

function GestureRow({ g, onOpen }: { g: Gesture; onOpen?: () => void }) {
  const meta = GESTURE[g.kind];
  return (
    <tr>
      <td style={{ whiteSpace: "nowrap", color: "var(--text-secondary)" }}>{when(g.at)}</td>
      <td style={{ whiteSpace: "nowrap" }}>
        <span style={{ display: "inline-flex", alignItems: "center", gap: 8 }}>
          <IconTile name={meta.icon} tone={meta.tone} size={24} variant="soft" />{meta.label}
        </span>
      </td>
      <td>
        {onOpen ? (
          <button type="button" onClick={onOpen} style={linkButton}>{boxName(g.label, g.barcode)}</button>
        ) : boxName(g.label, g.barcode)}
      </td>
      <td style={{ color: "var(--text-secondary)" }} title={gestureCotes(g) || undefined}>{gestureDetail(g)}</td>
      <td>{g.actor ?? "—"}</td>
    </tr>
  );
}

/** Une boîte : son état, la prochaine action, sa frise de vie. */
function BoxPanel({ id, onClose }: { id: string; onClose: () => void }) {
  const q = useQuery({ queryKey: ["box-follow-up", id], queryFn: () => getBoxFollowUp(id) });
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === "Escape") onClose(); };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);
  const v = q.data;
  // Rendu à la racine du document : l'animation d'entrée de la page (transform) accrocherait sinon le
  // panneau à la page au lieu de l'écran, hors de vue quand on clique une boîte en bas du journal.
  if (typeof document === "undefined") return null;
  return createPortal(
    <div role="dialog" aria-modal="true" aria-label="Frise de la boîte" onClick={onClose} style={{
      position: "fixed", inset: 0, zIndex: 60, background: "rgba(10, 14, 26, 0.45)", display: "flex", justifyContent: "flex-end",
    }}>
      <aside onClick={(e) => e.stopPropagation()} style={{
        width: "min(520px, 100%)", height: "100%", overflowY: "auto", background: "var(--surface-card)",
        boxShadow: "var(--shadow-lg)", padding: "20px 22px 32px",
      }}>
        <div style={{ display: "flex", alignItems: "flex-start", gap: 12 }}>
          <div style={{ flex: 1, minWidth: 0 }}>
            <div style={{ fontSize: 18, fontWeight: 700 }}>{v ? boxName(v.box.label, v.box.barcode) : "Boîte"}</div>
            {v && <code style={{ fontSize: 12, color: "var(--text-secondary)" }}>{v.box.barcode}</code>}
          </div>
          <Button size="sm" variant="ghost" onClick={onClose} icon={<Icons.close size={14} />}>Fermer</Button>
        </div>
        {q.isLoading && <p style={{ ...muted, padding: "16px 0" }}>Chargement…</p>}
        {q.isError && <Alert tone="danger">{(q.error as Error).message}</Alert>}
        {v && (
          <>
            <div style={{ display: "flex", gap: 6, flexWrap: "wrap", margin: "12px 0" }}>
              <StatusBadge meta={BOX_STAGE[v.box.stage]} />
              {v.overdue && <StatusBadge meta={{ label: "En retard", tone: "danger", icon: "alert" }} />}
            </div>
            <dl style={{ display: "grid", gridTemplateColumns: "auto 1fr", gap: "6px 14px", fontSize: 13, margin: "0 0 14px" }}>
              {v.box.stage !== "SHELVED" && v.box.stage !== "DESTROYED" && <>
                <dt style={dt}>{v.box.stage === "ON_LOAN" ? "Retour prévu" : "Depuis"}</dt>
                <dd style={dd}>{v.box.stage === "ON_LOAN" ? day(v.box.loanDue) : when(v.box.since)}</dd>
              </>}
              {v.box.by && <><dt style={dt}>Par</dt><dd style={dd}>{v.box.by}</dd></>}
              {v.box.fromPath && <><dt style={dt}>Place quittée</dt><dd style={dd}>{shortPath(v.box.fromPath)}</dd></>}
              {v.box.loanBorrower && <><dt style={dt}>Emprunteur</dt><dd style={dd}>{v.box.loanBorrower}</dd></>}
              <dt style={dt}>Dossiers</dt><dd style={dd}>{v.box.recordCount}</dd>
              <dt style={dt}>Créée</dt><dd style={dd}>{when(v.createdAt)}</dd>
            </dl>
            {v.nextAction && <Alert tone={v.overdue ? "warning" : "info"} title="Prochaine action">{v.nextAction}</Alert>}
            <div style={{ display: "flex", alignItems: "center", gap: 8, margin: "16px 0 8px", fontSize: 12,
              color: v.chainIntact ? "var(--success-700)" : "var(--danger-700)", fontWeight: 600 }}>
              {v.chainIntact ? <Icons.verify size={16} /> : <Icons.error size={16} />}
              {v.chainIntact ? "Chaîne d'audit de la boîte vérifiée : intacte" : "Chaîne d'audit de la boîte rompue : à signaler"}
            </div>
            <h3 style={{ ...sectionTitle, margin: "18px 0 2px" }}>Frise de vie · {v.gestures.length} gestes</h3>
            <p style={{ fontSize: 12, color: "var(--text-tertiary)", margin: "0 0 10px" }}>
              Le plus récent en haut, la création en bas : se lit de bas en haut.
            </p>
            <ol style={{ listStyle: "none", margin: 0, padding: 0, borderLeft: "2px solid var(--border-subtle)" }}>
              {v.gestures.map((g, i) => {
                const meta = GESTURE[g.kind];
                const detail = gestureDetail(g);
                return (
                  <li key={i} style={{ position: "relative", padding: "0 0 14px 22px" }}>
                    <span style={{ position: "absolute", left: -13 }}><IconTile name={meta.icon} tone={meta.tone} size={24} variant="soft" /></span>
                    <div style={{ fontSize: 13, fontWeight: 600 }}>{meta.label}</div>
                    {detail && <div style={{ fontSize: 13, color: "var(--text-secondary)" }} title={gestureCotes(g) || undefined}>{detail}</div>}
                    {g.cotes.length > 0 && <div style={{ fontSize: 12, color: "var(--text-tertiary)" }}>{gestureCotes(g)}</div>}
                    <div style={{ fontSize: 12, color: "var(--text-tertiary)" }}>
                      {g.at ? when(g.at) : "Date et auteur inconnus"}{g.actor ? ` · ${g.actor}` : ""}
                    </div>
                  </li>
                );
              })}
            </ol>
          </>
        )}
      </aside>
    </div>,
    document.body,
  );
}

/** Tableur pour le rapport du responsable des archives (point-virgule, lisible par Excel en français). */
function exportCsv(gestures: Gesture[], period: Period) {
  const cell = (v: string) => `"${v.replaceAll('"', '""')}"`;
  const rows = [["Date", "Heure", "Geste", "Boîte", "Code", "Détail", "Cotes", "Par"]];
  for (const g of gestures) {
    const d = new Date(g.at);
    rows.push([d.toLocaleDateString("fr-FR"), d.toLocaleTimeString("fr-FR"), GESTURE[g.kind].label,
      g.label ?? "", g.barcode ?? "", gestureDetail(g), g.cotes.join(" "), g.actor ?? ""]);
  }
  const csv = "﻿" + rows.map((r) => r.map(cell).join(";")).join("\r\n");
  const url = URL.createObjectURL(new Blob([csv], { type: "text/csv;charset=utf-8" }));
  const a = document.createElement("a");
  a.href = url;
  a.download = `journal-des-gestes-${period}-${new Date().toISOString().slice(0, 10)}.csv`;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  URL.revokeObjectURL(url);
}

const sectionTitle: React.CSSProperties = {
  fontSize: 12, fontWeight: 700, textTransform: "uppercase", letterSpacing: "0.06em",
  color: "var(--text-tertiary)", margin: "0 0 10px",
};
const muted: React.CSSProperties = { padding: 16, color: "var(--text-tertiary)", fontSize: 13 };
const selectStyle: React.CSSProperties = {
  fontSize: 13, padding: "7px 10px", borderRadius: 8, border: "1px solid var(--border-strong)",
  background: "var(--surface-card)", color: "var(--text-primary)",
};
const linkButton: React.CSSProperties = {
  border: "none", background: "none", padding: 0, font: "inherit", color: "var(--brand-500)", fontWeight: 600,
  cursor: "pointer", textAlign: "left",
};
/** Titre de colonne triable : garde l'allure du titre (majuscules, couleur) et devient un bouton. */
const sortButton: React.CSSProperties = {
  display: "inline-flex", alignItems: "center", gap: 5, width: "100%", border: "none", background: "none",
  padding: 0, font: "inherit", letterSpacing: "inherit", textTransform: "inherit", cursor: "pointer",
};
const dt: React.CSSProperties = { color: "var(--text-tertiary)" };
const dd: React.CSSProperties = { margin: 0 };
