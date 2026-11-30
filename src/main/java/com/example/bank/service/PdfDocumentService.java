package com.example.bank.service;

import com.example.bank.exception.BankException;
import com.example.bank.model.TransactionRecord;
import com.example.bank.model.TransactionStatus;
import com.example.bank.model.AccountStatementBalance;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Generates downloadable PDF statements and receipts from authorized transaction records. */
public final class PdfDocumentService {
    private static final Color NAVY = new Color(24, 45, 82);
    private static final Color BLUE = new Color(36, 95, 232);
    private static final Color MUTED = new Color(99, 114, 135);
    private static final float MARGIN = 42;
    private final PDType1Font regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    private final PDType1Font bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);

    public byte[] statement(String username, Long accountNumber, LocalDate from, LocalDate through,
                            TransactionStatus status, List<TransactionRecord> transactions) {
        return statement(username, accountNumber, from, through, status,
                new StatementSnapshot(transactions, List.of(), java.util.Map.of()));
    }

    public byte[] statement(String username, Long accountNumber, LocalDate from, LocalDate through,
                            TransactionStatus status, StatementSnapshot snapshot) {
        List<TransactionRecord> transactions = snapshot.transactions();
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Page page = new Page(document, "BANK STATEMENT", "Customer: " + username,
                    "Account: " + (accountNumber == null ? "All accessible accounts" : accountNumber) +
                            "    Period: " + dateOrAny(from) + " to " + dateOrAny(through) +
                            "    Status: " + (status == null ? "Any" : status));
            try {
                page.line("Generated: " + Instant.now(), MUTED, 9, regular);
                page.line("Transactions: " + transactions.size(), NAVY, 10, bold);
                page.line("Balances use successful ledger entries; filters affect listed rows only.", MUTED, 8, regular);
                for (AccountStatementBalance summary : snapshot.accountBalances())
                    page.line("Account " + summary.accountNumber() + "    Opening: " + summary.openingBalance().toPlainString() +
                            "    Closing: " + summary.closingBalance().toPlainString(), NAVY, 9, bold);
                page.gap(14);
                if (transactions.isEmpty()) page.line("No transactions matched the selected filters.", MUTED, 10, regular);
                for (TransactionRecord transaction : transactions) {
                    if (page.y < 95) {
                        page.close();
                        page = new Page(document, "BANK STATEMENT - CONTINUED", "Customer: " + username, "Account: " + (accountNumber == null ? "All accessible accounts" : accountNumber));
                    }
                    page.line(transaction.createdAt() + "     " + transaction.type() + " / " + transaction.status() + "     Amount: " + transaction.amount().toPlainString(), NAVY, 9, bold);
                    page.line("From: " + account(transaction.sourceAccount()) + "    To: " + account(transaction.destinationAccount()), MUTED, 8, regular);
                    page.line("Transaction ID: " + transaction.id(), MUTED, 8, regular);
                    if (accountNumber != null && snapshot.runningBalances().containsKey(transaction.id()))
                        page.line("Running balance: " + snapshot.runningBalances().get(transaction.id()).toPlainString(), BLUE, 8, bold);
                    if (transaction.failureReason() != null) page.line("Reason: " + transaction.failureReason(), MUTED, 8, regular);
                    if (transaction.details() != null) page.line("Details: " + transaction.details(), MUTED, 8, regular);
                    page.rule();
                }
            } finally { page.close(); }
            document.save(output);
            return output.toByteArray();
        } catch (IOException e) { throw new BankException("Could not generate the PDF statement.", e); }
    }

    public byte[] receipt(TransactionRecord transaction) {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Page page = new Page(document, "TRANSACTION RECEIPT", "AVENOR BANK · Banking Beyond Boundaries", "Generated: " + Instant.now());
            page.gap(20);
            page.labelValue("Transaction ID", transaction.id());
            page.labelValue("Status", transaction.status().toString());
            page.labelValue("Type", transaction.type().toString());
            page.labelValue("Amount", transaction.amount().toPlainString());
            page.labelValue("From account", account(transaction.sourceAccount()));
            page.labelValue("To account", account(transaction.destinationAccount()));
            page.labelValue("Initiated by", transaction.actorUsername());
            page.labelValue("Timestamp", transaction.createdAt().toString());
            if (transaction.failureReason() != null) page.labelValue("Failure reason", transaction.failureReason());
            if (transaction.details() != null) page.labelValue("Details", transaction.details());
            page.gap(24);
            page.line("This receipt reflects the recorded transaction status and amount.", MUTED, 9, regular);
            page.close();
            document.save(output);
            return output.toByteArray();
        } catch (IOException e) { throw new BankException("Could not generate the transaction receipt.", e); }
    }

    private String dateOrAny(LocalDate date) { return date == null ? "Any" : date.toString(); }
    private String account(Long account) { return account == null ? "—" : account.toString(); }

    private final class Page {
        private final PDPage pdfPage;
        private final PDPageContentStream stream;
        private float y;

        private Page(PDDocument document, String title, String subtitle, String metadata) throws IOException {
            pdfPage = new PDPage(PDRectangle.A4);
            document.addPage(pdfPage);
            stream = new PDPageContentStream(document, pdfPage);
            stream.setNonStrokingColor(BLUE);
            stream.addRect(0, pdfPage.getMediaBox().getHeight() - 88, pdfPage.getMediaBox().getWidth(), 88);
            stream.fill();
            y = pdfPage.getMediaBox().getHeight() - 36;
            text(title, MARGIN, y, Color.WHITE, 18, bold);
            y -= 22;
            text(subtitle, MARGIN, y, Color.WHITE, 9, regular);
            y -= 16;
            text(metadata, MARGIN, y, NAVY, 9, regular);
            y = pdfPage.getMediaBox().getHeight() - 112;
        }

        private void line(String value, Color color, float size, PDType1Font font) throws IOException {
            text(limit(value, 112), MARGIN, y, color, size, font);
            y -= size + 7;
        }

        private void labelValue(String label, String value) throws IOException {
            text(limit(label, 35), MARGIN, y, MUTED, 10, regular);
            text(limit(value, 82), MARGIN + 150, y, NAVY, 10, bold);
            y -= 25;
        }

        private void gap(float amount) { y -= amount; }

        private void rule() throws IOException {
            y -= 2;
            stream.setStrokingColor(new Color(225, 232, 241));
            stream.moveTo(MARGIN, y);
            stream.lineTo(pdfPage.getMediaBox().getWidth() - MARGIN, y);
            stream.stroke();
            y -= 13;
        }

        private void text(String value, float x, float y, Color color, float size, PDType1Font font) throws IOException {
            stream.beginText();
            stream.setFont(font, size);
            stream.setNonStrokingColor(color);
            stream.newLineAtOffset(x, y);
            stream.showText(ascii(value));
            stream.endText();
        }

        private void close() throws IOException { stream.close(); }
    }

    private String ascii(String value) {
        if (value == null) return "";
        return value.replaceAll("[^\\x20-\\x7E]", "?");
    }

    private String limit(String value, int max) {
        String safe = ascii(value);
        return safe.length() <= max ? safe : safe.substring(0, max - 3) + "...";
    }
}
