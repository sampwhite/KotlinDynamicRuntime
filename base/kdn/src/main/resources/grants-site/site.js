/*
 * What every page of the grants demo's member site shares (issues #2007 and #2022): the fund's words from its copy file,
 * who is signed in, in the header, and its sections rising into view. Plain JavaScript over embed.js's `window.kdr`,
 * which loads before it (both are `defer`).
 *
 * Each page's own script waits for `grantsSite.ready`, which settles once the page knows who is signed in.
 */
(function () {
  "use strict";

  /** The client the site's visitors join, and the copy file its words are in. */
  const client = "grantsdemo";
  const copyFile = "grantsSite";

  const $ = id => document.getElementById(id);

  /**
   * The fund's decision on [form], once a reviewer has committed it: "approved", "denied", or null while it is still
   * under review. The decision is the review's score trait's, and is final only once the review's commit step has been
   * given, so a page asks for the form with its approvals (`withApprovals: true`) and shows nothing sooner. The fund's
   * applicant is not sent the score sooner either (its read rule), but a reviewer is, so the page still checks.
   */
  function decisionOf(form) {
    const committed = (form.approvals || []).some(a => a.workflow === "review" && a.task === "commit");
    if (!committed) return null;
    const score = (form.traits && form.traits.score) || {};
    return score.decision || null;
  }

  /**
   * An element [tag] showing the copy key [key] of the site's file, with [text] until the fund's words arrive: what a
   * page draws after its words were filled, so it calls [refillCopy] once it has drawn.
   */
  function copyElement(tag, key, text) {
    const el = document.createElement(tag);
    el.setAttribute("data-kdr-copy", key);
    el.textContent = text;
    return el;
  }

  /** A decision's words, `approved` or `denied`: its copy key under `decision`, and what the page shows until they arrive. */
  function decisionElement(tag, decision) {
    return decision === "approved"
      ? copyElement(tag, "decision.approved", "Approved")
      : copyElement(tag, "decision.denied", "Denied");
  }

  /**
   * The kinds of project, by the value the application holds, with what a page shows until the fund's words arrive (the
   * copy's `types` namespace). Each value names its drawing in art.svg too.
   */
  const kinds = {
    garden: "Gardens and green space",
    art: "Public art",
    repair: "Repair and reuse",
    gathering: "Gathering spaces",
    learning: "Youth and learning",
    other: "Something else",
  };

  /** Riverbend's neighborhoods, by the value the application holds: names, so not the copy's. */
  const neighborhoods = {
    hollisFlats: "Hollis Flats",
    millLane: "Mill Lane",
    ferryPoint: "Ferry Point",
    upperWeir: "Upper Weir",
    coopersBend: "Cooper's Bend",
    oldOrchard: "Old Orchard",
  };

  /** A trait's data on [form], or an empty object when it has none. */
  function traitOf(form, traitId) {
    return (form.traits && form.traits[traitId]) || {};
  }

  /** The kind of project [form] is, as its value: one the site knows, or `other`. */
  function kindOf(form) {
    const kind = traitOf(form, "proposal").projectType;
    return kinds[kind] ? kind : "other";
  }

  /** The words for the kind [kind], as an element [tag] showing its copy key. */
  function kindElement(tag, kind) {
    return copyElement(tag, "types." + kind, kinds[kind] || kinds.other);
  }

  /** A drawing from art.svg, by its id, decorative: a label beside it says what it is. */
  function artElement(id, className) {
    const ns = "http://www.w3.org/2000/svg";
    const svg = document.createElementNS(ns, "svg");
    svg.setAttribute("aria-hidden", "true");
    if (className) svg.setAttribute("class", className);
    const use = document.createElementNS(ns, "use");
    use.setAttribute("href", "art.svg#" + id);
    svg.append(use);
    return svg;
  }

  /** Whole dollars, as the fund writes them: `$1,800`. */
  function dollars(amount) {
    const n = Number(amount);
    return Number.isFinite(n) ? "$" + n.toLocaleString("en-US", { maximumFractionDigits: 0 }) : "";
  }

  /** The steps an application crosses, as the welcome page's stones show them: copy key, words, and drawing. */
  const steps = [
    ["applied", "Apply", "stepApply"],
    ["budget", "Budget", "stepBudget"],
    ["review", "Under review", "stepReview"],
    ["decided", "Decided", "stepDecided"],
  ];

  /**
   * Where [form] stands among the [steps]: which are done, and the one it is on (`current`, or -1 once decided). It is
   * applied once it exists; its budget is done once it has a line; its review, and the decision, once a reviewer has
   * committed the decision. Until its budget has a line, that is the step it is on, though a reviewer may begin sooner.
   */
  function standingOf(form) {
    const hasBudget = (traitOf(form, "budget").lines || []).length > 0;
    const decision = decisionOf(form);
    const done = [true, hasBudget, !!decision, !!decision];
    return { done, current: decision ? -1 : hasBudget ? 2 : 1, decision };
  }

  /**
   * The stones of [form]'s application, each done, the one it is on, or ahead; the last says the decision once made.
   * While the budget is the stone it is on, that stone links to its budget page, at [budgetHref] (issue #2029).
   */
  function trackElement(form, budgetHref) {
    const { done, current, decision } = standingOf(form);
    const ol = document.createElement("ol");
    ol.className = "track";
    steps.forEach(([key, words, art], i) => {
      const li = document.createElement("li");
      li.className = done[i] ? "done" : i === current ? "current" : "ahead";
      if (i === current) li.setAttribute("aria-current", "step");
      if (i === 3 && decision) li.classList.add(decision);
      const stone = document.createElement("span");
      stone.className = "stone";
      stone.append(artElement(art));
      const label = i === 3 && decision ? decisionElement("span", decision) : copyElement("span", "journey." + key, words);
      if (key === "budget" && i === current && budgetHref) {
        const link = document.createElement("a");
        link.href = budgetHref;
        link.append(stone, label);
        li.append(link);
      } else {
        li.append(stone, label);
      }
      ol.append(li);
    });
    return ol;
  }

  /** Fills the fund's words into what a page drew after it loaded. */
  function refillCopy() {
    return kdr.fillCopy(copyFile).catch(() => {});
  }

  /** A failed call's message, as the visitor should read it. */
  function messageOf(e) {
    return (e && e.message) || "Something went wrong. Please try again.";
  }

  /** Shows [e]'s message in the element [id], or clears it when there is none. */
  function showError(id, e) {
    const el = $(id);
    if (el) el.textContent = e ? messageOf(e) : "";
  }

  /**
   * Who is signed in here: the visitor's user in the fund's client, or null. A person signed in to another client, in
   * the full application, is not signed in to the fund until they sign in from the site, which gives them a user here.
   */
  async function member() {
    const me = await kdr.me();
    return me && me.userId && me.client === client ? me : null;
  }

  /** The header's line about who is signed in, with a way in or out. */
  function drawWho(me) {
    const nav = document.querySelector("nav.who");
    if (!nav) return;
    nav.textContent = "";
    if (me) {
      nav.append("Signed in as " + (me.name || me.authId) + " · ");
      const out = document.createElement("button");
      out.type = "button";
      out.textContent = "Sign out";
      out.onclick = async () => {
        await kdr.signOut();
        location.href = "index.html";
      };
      nav.append(out);
    } else {
      const link = document.createElement("a");
      link.href = "sign-in.html";
      link.textContent = "Sign up or sign in";
      nav.append(link);
    }
  }

  /**
   * Sections marked `reveal` rise into place as they scroll into view: asked for here, so a page without this script
   * shows them all at once, and never for a visitor whose system asks for reduced motion, whose drawings stand still too.
   */
  function revealOnScroll() {
    const reduced = matchMedia("(prefers-reduced-motion: reduce)").matches;
    if (reduced) {
      for (const svg of document.querySelectorAll("svg")) if (svg.pauseAnimations) svg.pauseAnimations();
      return;
    }
    const sections = document.querySelectorAll(".reveal");
    if (!sections.length || !("IntersectionObserver" in window)) return;
    const seen = new IntersectionObserver(entries => {
      for (const entry of entries) {
        if (!entry.isIntersecting) continue;
        entry.target.classList.add("shown");
        seen.unobserve(entry.target);
      }
    }, { rootMargin: "0px 0px -8% 0px" });
    document.documentElement.classList.add("reveals");
    sections.forEach(el => seen.observe(el));
  }

  revealOnScroll();

  const ready = (async () => {
    // The fund's own words, where its administrators changed them; a page keeps its own while they load, or if they fail.
    kdr.fillCopy(copyFile).catch(() => {});
    let me = null;
    try {
      me = await member();
    } catch (e) {
      // The node cannot be reached: the page still reads, and its calls say what is wrong.
    }
    drawWho(me);
    return me;
  })();

  window.grantsSite = {
    client, $, showError, messageOf, member, drawWho, ready, decisionOf, copyElement, decisionElement, refillCopy,
    kinds, neighborhoods, traitOf, kindOf, kindElement, artElement, dollars, standingOf, trackElement,
  };
})();
