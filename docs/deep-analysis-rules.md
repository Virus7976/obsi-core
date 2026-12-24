# Notes on the gold analysis: 8xHGLT0pQF0 (Jack Neel x Gary the Numbers Guy)

Files: `gold.md` (final note, 16 topics, about 520 time links) and `gold.src.md` (same text with `{h:mm:ss}` tokens; `../build_gold.py` turns the tokens into links and fails on any time that is not a real caption mark).

## What made this video hard

1. **The core claim is scattered over three hours.** The 2027 crash comes up at 2:22, 13:49, 23:49, 26:01, 52:02, 1:03:01, 2:52:34 and 2:55:38, each time with a slightly different detail (May, Japan in February, 60-90 days, -40%, goat vs ox). A chunk-by-chunk summary gives eight half-claims instead of one complete one.
2. **The video title's claim is a small part.** "33 days" is one tweet discussed for about a minute (55:55-56:48), and in speech he says **30** days. A model that trusts the title will overweight it and miss the contradiction.
3. **Examples carry the reasoning.** Almost every claim is "proved" by a story (1931 goat year, Japan 1991, Kobe's helicopter, Tate in Miami, the 2015 Finals). The critical information is the rule each example illustrates (goat year hurts ox institutions; leaders in their enemy year fail), which is never stated as a rule in one place.
4. **Tangents run far from the topic.** About a third of the runtime is race, women, religion, influencer feuds and basketball stories. Some tangents hold real claims (the Iran war is "a war against China"; Obama put Trump in office), some are pure opinion. Dropping all of it loses claims; keeping all of it buries the main argument.
5. **The question is the host's, the claim is the guest's.** Several key claims are spoken only by the host and confirmed with "Correct" or "Yes" (the Obama, Netanyahu, Wall Street, NATO, CCP ox list at 1:03:01; the Oct 1 and Oct 4 posts; the intro's prediction record). ">>" marks are unreliable: they sometimes split one speaker's sentence and sometimes miss a change.
6. **Caption errors on names.** "Chi" = Xi, "USDC" = FDIC (he later says "Federal Insurance"), "Rock" = Grok, "Fluentez"/"Nick Flint" = Fuentes, "Jamie Diamond" = Dimon, "Hurry and Brock" = Hillary and Barack, "Clab/Klab" = probably Clavicular, "Professor G" = an unnamed Canadian commentator, "Jekyll Island" = probably *The Creature from Jekyll Island*, "7-Eleven path" = seven life path, "spirit destiny" unclear.
7. **Caption errors on numbers and years.** "216" and "215" mean 2016 and 2015; "January 7th" in DC means January 6; "since 2002" in Ukraine probably means 2022; "180 a $1.80" is $1.80; "1st 10th 1928th" is "1st, 10th, 19th, 28th". Numbers must be normalised without inventing a value.
8. **Hedged and shifting numbers.** He gives ranges and then narrows them (fiat "at most 10 years", then "by 2039", then "maybe one year"; crash "next year", "maybe 2033"). A good note keeps the range and the hedge, not the most dramatic point.
9. **He corrects himself.** Musk's child "on the 28th" becomes "on the 20th" an hour later; the 33-day tweet becomes 30 days. Both versions need to appear.
10. **Three sponsor reads** (Chime, Base44, and a host read for Gary's own Q app) sit in the middle of claims and reuse the topic's vocabulary (savings, AI, numerology), so they leak into summaries. The guest also names a food company and says he is not paid.
11. **Strong, offensive social views.** A cheap model either drops them entirely or editorialises. The target is to list them once, briefly, as said, with links, in their own section.
12. **Support level needs honesty without debunking.** Most evidence is astrological pattern, anecdote, anonymous insiders or self-report. The note has to say that plainly (weak/none) without arguing back, and keep fact checks in "Questions worth checking".

## Rules a prompt must state (for DeepSeek or another cheaper model)

1. **Read the whole transcript before writing anything, then group by topic, never by time.** Each topic gathers every passage on it from anywhere in the video. One topic must never appear twice.
2. **One bullet = one distinct claim, ending with a link for EVERY place it is said** (up to 4, then "+N more"). Merge repeats into the bullet; do not repeat a claim in a second bullet with a different wording.
3. **Copy times only from the `[h:mm:ss]` marks in the transcript; never estimate.** Build each link as `[h:mm:ss](https://youtu.be/ID?t=SECONDS)` with seconds = h*3600 + m*60 + s. Link to the mark where the claim starts, not where the question was asked, unless the claim exists only in the question.
4. **Keep the exact numbers, dates, names and hedges.** "Around May", "at least 40%", "maybe 2029", "30 days (33 in the tweet)". If the speaker gives two versions, show both. Never round, never pick the more dramatic one.
5. **For every example, state the point it is used to prove.** Format: "Example: [story in a few words]: used to show [rule]. [link]". Pull the general rule up into the topic's bullets.
6. **Attribute correctly.** A claim only the host states and the guest confirms is written as the guest's claim with the confirmation link; the host's own opinions and chit-chat are left out. Do not trust ">>" alone; check who is answering.
7. **Fix obvious caption errors only when the context makes them certain** (Xi for "Chi", FDIC for "USDC", 2016 for "216"), and mark uncertain fixes as "(captions: "x"; inferred)". Never invent a name that is not supported.
8. **Skip sponsor reads completely**, including a host read for the guest's own product. List them once, on one line near the top, with start and end times. An unpaid product mention by the guest gets a single link in that line.
9. **Order topics by importance to the video's main argument**, not by order of appearance. The title claim is not automatically the first topic; the claim the speaker returns to most is.
10. **Neutral tone.** Describe, do not endorse, rebut or moralise. Offensive or extreme views go in their own short section "as said", one line each, with links. Fact checks go only in "Questions worth checking".
11. **Rate support by what the video itself offers:** strong (data, documents, named verifiable sources), moderate (a checkable specific event), weak (pattern, anecdote, self-report), none (assertion or anonymous source). Say what the evidence is in a few words.
12. **No fluff, no em dashes, no invented content.** Every bullet must point to a moment in the transcript; delete greetings, compliments, jokes, "as I said before" and restated questions. Before finishing, check that no topic is missing, no time link is outside the transcript, and no bullet lacks a link.
