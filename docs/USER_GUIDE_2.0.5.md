# User Guide — Banking Simulator 2.0.5

## Start the simulator

Use Java 17 or newer. From the project folder, run:

```powershell
java -jar target/banking-simulator-2.0.5-all.jar
```

The default interface is the console. Start the local web interface with `--web`, or the JavaFX desktop interface with `--desktop`. The first run creates a local H2 database under `data/`.

## First login and account setup

Register a customer account and sign in. On the first account opening, enter a 4–6 digit numeric Transaction PIN and confirmation. The service verifies the values and stores a salted PBKDF2 hash. Later account openings reuse that customer's configured PIN. A customer without a PIN cannot complete account opening through the service.

Choose Savings or Current, enter an opening amount, and submit. Savings applies its configured minimum balance rule; Current has no minimum in the simulator. See the account page for balance, activity, statement, status, and closure actions.

## Common banking workflows

- **Send Money:** choose a source account and saved beneficiary or enter a recipient account number. Verify the recipient, enter amount, remarks, and Transaction PIN, review, then confirm. The server checks ownership, account status, limits, balance, PIN, and duplicate request key.
- **Deposit / Withdraw:** select an account and amount, review the confirmation dialog, then submit. Deposits model external cash entering the simulator.
- **Transactions / Statements:** filter by account, date, amount, type, status, text, or transaction ID. Sort and page results, then export the filtered view in a supported format.
- **FD / RD:** review the simulator rate and maturity estimate before booking. Premature closure may apply the configured penalty. RD installments are processed as simulator actions.
- **UPI, bill pay, cards, forex, insurance and investments:** these are simulated local workflows. They do not contact a provider or execute real transactions.

## Safety and privacy

Keep the password and Transaction PIN private. The dashboard eye control masks/reveals displayed balances. Use Safety Centre for PIN/password changes and account security actions. Admin credentials and seeded demo accounts, if enabled in the local configuration, are for isolated demonstrations only.

See `KNOWN_LIMITATIONS_2.0.5.md` before relying on the simulator for anything beyond a local educational demonstration.
