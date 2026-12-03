/*
 * What every page of the grants demo's member site shares (issue #2007): the fund's words from its copy file, and who is
 * signed in, in the header. Plain JavaScript over embed.js's `window.kdr`, which loads before it (both are `defer`).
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
   * given, so a page asks for the form with its approvals (`withApprovals: true`) and shows nothing sooner.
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

  /** The decision's words: its copy key under `decision`, and what the page shows until the words arrive. */
  function decisionElement(tag, decision) {
    if (decision === "approved") return copyElement(tag, "decision.approved", "Approved");
    if (decision === "denied") return copyElement(tag, "decision.denied", "Denied");
    return copyElement(tag, "decision.pending", "Under review");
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
  };
})();
