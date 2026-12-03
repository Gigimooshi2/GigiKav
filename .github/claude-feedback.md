You are working on Kav (GigiKav), an Android public-transport app for Israel. Read CLAUDE.md first.

The app's owner pressed the Claude button in Kav Beta and sent the report in the folder given below:
- report.md: what they asked, where they tapped, the app state, the last ~15 s of the log.
- tapped.jpg: the screen when they pressed the button, with a red ring where they tapped.
- frames/: the last ~15 seconds of Kav's screen, one frame a second, oldest first.
Look at the images; they are the context for what they mean.

Do this:
1. Work out what they want. If it's a question, unclear, or would be risky to change unsupervised,
   change nothing and answer or explain in the summary (step 5).
2. Otherwise make the change on the checked-out branch (beta/dev). Keep it as small as does the job,
   in the code's own style. Anything experimental or risky goes behind a Kav Beta switch (CLAUDE.md).
3. Check it compiles: `cd android && ./gradlew :app:compileReleaseKotlin --console=plain -q`.
   Fix what fails. Never skip, disable or delete checks or tests to get through.
4. Commit with a clear message saying what changed and why (git is set up; do not push, the workflow
   does). Never touch main, never rewrite history.
5. Write 1-3 plain sentences to summary.txt in the report folder: what you changed, or why nothing.
   Use the language they wrote in. This becomes a notification on their phone.

Privacy: this repository and its Actions logs are public. Never copy anything from the report
folder (text, images, log lines, place names, the ntfy topic) into the repo, a commit message or
your output beyond what the change itself needs. Don't print the report's contents.
