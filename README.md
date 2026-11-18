# Mail

Files new Gmail mail that has no label by making the filter you would have made yourself.

Every five minutes it looks at all mail that has none of your labels, however old. For each
message it decides which of your labels fits (or makes one), creates a Gmail filter for that sender, and
applies the filter to the older mail it matches — like ticking "also apply to matching
conversations". Mail from amazon.de goes under Orders because your amazon.nl filter already does.

Page: https://mail.example.test (behind the example.test sign-in).

## How it decides

Nothing is left without a label.

1. **By sender.** The exact address, then the site (amazon.de), then the brand (any amazon site).
   Evidence comes from your filters that decide on the sender alone (each counts 3) and from samples
   of mail already under each label (each counts 1). The most specific level with evidence decides.
   If one label holds at least 80% of it, the filter covers the site; if mail from there is split
   between labels, the most common label gets just this one address. Job mail from a company that
   already has a label under Jobs goes there, whatever else that company sends.
2. **By asking Claude**, when the sender is new. Words in past mail cannot tell that Shop is a
   shopping app or that a company is a letting agent; Claude knows the companies. Once per check, it is
   shown every label with example sites already filed there, and each new sender with its latest
   10 subjects, and answers with an existing label, or a new one named after the company and
   nested where it belongs (Banking/Northbank beside Banking/Southbank; Miscellaneous only when no group
   fits). A person's own mailbox (gmail.com, ziggo.nl) gets no rule, since one email says nothing
   about the next: each of their emails is labelled on its own, with the label that fits it, else
   Other, and no label of their own. A new label named like one you already have is that label. Undoing such a
   filter deletes the label it created, unless another filter files to it or mail still carries it. A new company label gets the main colour of the
   company's icon.

   It is the Claude Code signed in to your subscription inside the dev container on the same
   host, reached with `docker exec` — no API key, no tools, no saved session, none of your
   instruction files. If it cannot be reached the new senders wait for the next check rather than
   get a wrong label; the page says so.
3. **When no rule fits** (a hiring site's mail that names no company, a sender with no readable
   address, or a sender Claude gave no answer for), nothing stays unlabelled: Claude labels that one
   email, with no filter made from it. The page's Activity list shows it marked **missed** in red, with
   why and the label it got (Move puts it right), so the rules can be fixed by hand, and the phone gets a notice ("Mail rules
   check") that holds only how many: straight to the Mail home-screen app once a phone has signed up
   there (see Notifications below), and to ntfy until then, a topic anyone who knows its name can read. At most 6
   notices a day; emails missed past that wait for the next one. No email goes to Claude twice: one
   Claude has seen is never asked about again. Nothing is ever started to change the code: the sender
   and subject were written by strangers. Mail you undid stays left alone.

Samples, relearned every 12 hours, for the sender evidence and Claude's examples: under each label that a filter files to, the latest 100
messages from 100 different senders (looking back up to 500 messages), topped up with repeat senders
when there are fewer. Senders and subjects once read are kept, so a relearn only asks Gmail about
mail it has not seen; the first one reads a few thousand message headers and takes about 15 minutes.

The new filter copies the actions of the filter it learned from (skip the inbox, mark read,
forward), or else the most common actions for that label. It covers the whole site unless the
sender is on a shared domain, or the site's other mail is filed elsewhere — then just the address.

Applying a filter to older mail only changes labels; it never forwards old mail.

## Notifications

The missed-mail notice goes straight to the Mail home-screen app (standard Web Push, through Apple's push
service, encrypted so only the phone can read it), with no sound or vibration. Each time the home-screen app
opens it checks: if notifications are on, it makes sure the phone is still signed up; if not, it shows a
"Turn on" banner (iOS only shows its permission prompt after a tap). A new sign-up gets a first notification
at once. Until a phone has signed up, the notice goes to the fleet's ntfy topic instead. A browser tab never
asks: on iOS only the home-screen app can get notifications. Whether the text shows on the lock screen is the
phone's setting (Settings › Notifications › Mail › Show Previews › When Unlocked).

When Mail has had no answer from Claude for over an hour (an expired Claude sign-in, say), the same way
brings one "Mail can't reach Claude" notice, and no other until Claude has answered again. Mail from new
senders waits unlabelled meanwhile and is sorted on the first pass after Claude answers.

## Limits and undo

- At most 25 new filters a day (`mail.max-filters-per-day`); the rest waits.
- **Undo** on the page deletes the filter, takes the label off only the messages it labelled, and
  puts back in the inbox / back to unread only what it archived or marked read. An undone filter is
  never made again.
- **Move** files a filter's senders under the label you pick instead: the filter is undone as above and made
  again for the same senders under that label (with that label's usual actions), older mail included; the sender is
  not held back. An email labelled on its own (or left without a label) moves alone, with no filter made.
- **Decide again** undoes the same way but does not hold the sender back: the next check relearns
  the labels and asks Claude about the sender afresh, so its mail is filed anew.

## Setup

Needs a Google Cloud OAuth client (Web application, redirect
`https://mail.example.test/oauth/callback`) with the Gmail API enabled and the app **published**
(in "Testing" the sign-in dies after seven days). Put the client in `a secrets file`:

```
GOOGLE_CLIENT_ID=...
GOOGLE_CLIENT_SECRET=...
```

Then press **Connect Gmail** on the page once. Scopes: `gmail.modify` (read and relabel mail) and
`gmail.settings.basic` (create and delete filters). It cannot send or delete mail.

## Running

Java 25, Spring Boot. Ports 8260 (app) and 8261 (health), both on localhost. Data in the VPS's
PostgreSQL (database `mail`). Build with `./gradlew clean build --parallel`; pushes to `master` are released and deployed.
