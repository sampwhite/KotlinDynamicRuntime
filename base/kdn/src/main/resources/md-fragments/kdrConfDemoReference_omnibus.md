/- The `reference` deployment flavor's copy from kdn (issue #1221): each of the conference demo's workflow pages
   links to the walkthrough page that explains it, through the help line under the page's title. The demo's own
   bundles are not changed -- this is copy beside them -- so the documentation that shows the bundles still
   matches. A signed-in visitor's home page links to the walk-through, with a line on each of its parts (issue #1429). -/

# !workflowHelp
# @confdemo
# +createTalk How this form is built from configuration: [Creating a talk](/docs/demo-client/create-talk.md).
# +talkCoreDetails How this form is built from configuration: [The talk's core details](/docs/demo-client/talk-core-details.md).
# +abstract How this form is built from configuration: [The abstract](/docs/demo-client/abstract.md).
# +review How this form is built from configuration: [Committee review](/docs/demo-client/committee-review.md).
# +logistics How this form is built from configuration: [Workshop logistics](/docs/demo-client/workshop-logistics.md).

# !home
# @publicHome
# +walkThrough
New here? [The walk-through](/docs/walk-through.md) shows you the site a step at a time, in four parts:

1. **Describe it to the AI.** Make a client, tell its AI assistant what you want, and try, publish, and use what it
   builds. This is the quickest way to see what the site does.
2. **The conference demo.** Submit a talk as a speaker, review it and accept it as the committee, and confirm it as an
   organizer.
3. **Configure it yourself.** Look at what the assistant made in the site's editors. Then build a form and a workflow of
   your own there, publish them, and have one other person try them first.
4. **For developers.** Have an AI assistant write a workflow as JSON, or write it by hand, add an approval to it, and
   call the API.
