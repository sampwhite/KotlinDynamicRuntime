/- Copy for the endpoint catalog page (issue #1633): for now, the "What is this?" explanation beside its heading. The
   page's other words are still in the webapp, and belong here as they are moved. Named by the shell's UI-config after
   the home file, since the page has no UI-config of its own. -/

/-where none: the endpoint catalog's explanation, an administrator's page. -/
# @endpointList
# +whatIsThis
The endpoints you may call, as this site describes them: each one's path, what it takes, and what it answers. One you
may not call is never listed. Most people are shown the **public API**, the endpoints documented for programs to
use, and the endpoints made for a client they administer. The deployment's own operators, signed in with its
environment's authentication, are shown every endpoint they may call, and can narrow the list by its tags or to the
public API alone. Select one to see its input and output, and to call it from a form.

A program calls the same endpoints with an API key. [Using the API](/docs/api-guide.md) says how: what a client is
made of, what every call has in common, and a recipe for each job. Who may call each part of the API is in
[the roles and access reference](/docs/reference/roles-and-access.md).
