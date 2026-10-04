# mail-sorter

Files new Gmail mail that has no label by making the filter you would have made yourself.

Every five minutes it looks at mail from the last two days that has none of your labels. For each
message it decides which of your existing labels fits, creates a Gmail filter for that sender, and
applies the filter to the older mail it matches — like ticking "also apply to matching
conversations". Mail from amazon.de goes under Orders because your amazon.nl filter already does.

Page: https://sorter.example.test (behind the example.test sign-in).

## How it decides

Nothing is left without a label.

1. **By sender.** The exact address, then the site (amazon.de), then the brand (any amazon site).
   Evidence comes from your filters that decide on the sender alone (each counts 3) and from samples
   of mail already under each label (each counts 1). The most specific level with evidence decides.
   If one label holds at least 80% of it, the filter covers the site; if mail from there is split
   between labels, the most common label gets just this one address.
2. **By its words**, when the sender is new. A naive Bayes reader over the sender's name, the subject
   and the site, trained on the same samples. It picks an existing label only when at least 97% sure,
   never for personal mailboxes (gmail.com, hotmail, ISP addresses), and never for a label that holds
   one company's mail: Northbank reads like Southbank, but does not belong in Banking/Southbank.
3. **A label of its own.** Otherwise the site gets a new label named after it, beside the closest
   label when that is at least 50% likely (Banking/Southbank is closest, so Banking/Northbank), else under
   Miscellaneous. A label of that name you made by hand is used instead. A personal mailbox does not
   get a label per person: that one address goes to the closest label when it is at least 50%
   likely, else to Other. Undoing such a filter deletes the label it created.

Training samples, relearned every 12 hours: under each label that a filter files to, the latest 100
messages from 100 different senders (looking back up to 500 messages), topped up with repeat senders
when there are fewer. Senders and subjects once read are kept, so a relearn only asks Gmail about
mail it has not seen; the first one reads a few thousand message headers and takes about 15 minutes.

The new filter copies the actions of the filter it learned from (skip the inbox, mark read,
forward), or else the most common actions for that label. It covers the whole site unless the
sender is on a shared domain, or the site's other mail is filed elsewhere — then just the address.

Applying a filter to older mail only changes labels; it never forwards old mail.

## Limits and undo

- At most 25 new filters a day (`sorter.max-filters-per-day`); the rest waits.
- **Undo** on the page deletes the filter, takes the label off only the messages it labelled, and
  puts back in the inbox / back to unread only what it archived or marked read. An undone filter is
  never made again.

## Setup

Needs a Google Cloud OAuth client (Web application, redirect
`https://sorter.example.test/oauth/callback`) with the Gmail API enabled and the app **published**
(in "Testing" the sign-in dies after seven days). Put the client in `a secrets file`:

```
GOOGLE_CLIENT_ID=...
GOOGLE_CLIENT_SECRET=...
```

Then press **Connect Gmail** on the page once. Scopes: `gmail.modify` (read and relabel mail) and
`gmail.settings.basic` (create and delete filters). It cannot send or delete mail.

## Running

Java 21, Spring Boot. Ports 8260 (app) and 8261 (health), both on localhost. Data in `./data`
(H2). Build with `./gradlew clean build --parallel`; pushes to `master` are released and deployed.
