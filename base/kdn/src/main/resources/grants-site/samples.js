/*
 * Sample applications for the grants demo's member site (issue #2022): what a visitor who is not signed in sees on the
 * applications pages, so the demo shows them as a signed-in applicant would see them. Each is shaped as `kdr.myForms`
 * and `kdr.getForm` answer, so the pages draw them with the code that draws real ones, and each page says plainly that
 * they are made up. They are the demo's data, not the fund's words, so they are not in the copy file.
 *
 * Loaded after site.js, which it adds to as `grantsSite.samples`, by the two pages that show them.
 */
(function () {
  "use strict";

  /** When a sample was started: [days] before today, so the samples never look old. */
  const daysAgo = days => new Date(Date.now() - days * 24 * 60 * 60 * 1000).toISOString();

  /** The decision's commit, as a form's approvals give it: what makes a sample's decision final. */
  const committed = [{ workflow: "review", task: "commit" }];

  grantsSite.samples = [
    {
      id: "toolLibrary",
      createdAt: daysAgo(2),
      traits: {
        "kdr:name": { name: "Hollis Flats tool library" },
        request: { amount: 1500 },
        proposal: {
          projectType: "repair", neighborhood: "hollisFlats", serves: 250,
          whyItMatters: "A shed of ladders, saws, and drills that anyone on the Flats can borrow, so nobody buys a tool " +
            "they use once a year.\n\nThe tenants' association runs it on Saturday mornings.",
        },
      },
      approvals: [],
    },
    {
      id: "storyWalk",
      createdAt: daysAgo(9),
      traits: {
        "kdr:name": { name: "Cooper's Bend story walk" },
        request: { amount: 2400 },
        proposal: {
          projectType: "learning", neighborhood: "coopersBend", serves: 600,
          whyItMatters: "The pages of a picture book on posts along the river path, a new book each season, chosen by " +
            "the children of the Bend's school.",
        },
        budget: {
          lines: [{ item: "Weatherproof frames", cost: 1600 }, { item: "Posts and fixings", cost: 500 }, { item: "Books", cost: 300 }],
        },
      },
      approvals: [],
    },
    {
      id: "pollinators",
      createdAt: daysAgo(31),
      traits: {
        "kdr:name": { name: "Ferry Point pollinator garden" },
        request: { amount: 1800 },
        proposal: {
          projectType: "garden", neighborhood: "ferryPoint", serves: 400,
          whyItMatters: "The bare strip beside the ferry landing, planted with native flowers for the bees, and benches " +
            "for the people waiting.",
        },
        budget: { lines: [{ item: "Plants and seed", cost: 900 }, { item: "Soil and mulch", cost: 500 }, { item: "Benches", cost: 400 }] },
        score: {
          decision: "approved",
          notes: "A strip everyone passes and nobody loves yet. Plant it this spring, and send us a photo in June.",
        },
      },
      approvals: committed,
    },
  ];

  /** The sample whose id is [id], or null. */
  grantsSite.sample = id => grantsSite.samples.find(form => form.id === id) || null;
})();
