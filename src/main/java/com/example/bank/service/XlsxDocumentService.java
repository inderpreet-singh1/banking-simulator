package com.example.bank.service;

import com.example.bank.exception.BankException;
import com.example.bank.model.FraudAlert;
import com.example.bank.model.TransactionRecord;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Excel workbook export for authorized transaction statements and fraud reports. */
public final class XlsxDocumentService {
    private static final String[] TRANSACTION_HEADERS = {
            "Transaction ID", "Type", "Status", "Source Account", "Destination Account", "Amount (exact)",
            "Failure Reason", "Details", "Actor", "Created At"
    };
    private static final String[] FRAUD_HEADERS = {
            "Alert ID", "Transaction ID", "Actor", "Account", "Rule", "Severity", "Risk Score",
            "Review Status", "Reviewed By", "Created At", "Reviewed At", "Description"
    };

    public byte[] transactions(List<TransactionRecord> records) {
        return workbook("Transactions", TRANSACTION_HEADERS, records, record -> new String[]{
                record.id(), record.type().name(), record.status().name(), text(record.sourceAccount()),
                text(record.destinationAccount()), record.amount().toPlainString(), text(record.failureReason()),
                text(record.details()), record.actorUsername(), record.createdAt().toString()
        });
    }

    public byte[] fraudAlerts(List<FraudAlert> alerts) {
        return workbook("Fraud Alerts", FRAUD_HEADERS, alerts, alert -> new String[]{
                alert.id(), alert.transactionId(), alert.actorUsername(), text(alert.accountNumber()), alert.ruleCode(),
                alert.severity(), Integer.toString(alert.riskScore()), alert.reviewStatus().name(),
                text(alert.reviewedBy()), alert.createdAt().toString(), text(alert.reviewedAt()), alert.description()
        });
    }

    private <T> byte[] workbook(String sheetName, String[] headers, List<T> rows, Function<T, String[]> values) {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet(sheetName);
            sheet.createFreezePane(0, 1);
            sheet.setDefaultColumnWidth(18);

            CellStyle headerStyle = workbook.createCellStyle();
            Font headerFont = workbook.createFont();
            headerFont.setBold(true);
            headerFont.setColor(IndexedColors.WHITE.getIndex());
            headerStyle.setFont(headerFont);
            headerStyle.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());
            headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            headerStyle.setAlignment(HorizontalAlignment.CENTER);
            headerStyle.setVerticalAlignment(VerticalAlignment.CENTER);
            headerStyle.setBorderBottom(BorderStyle.THIN);

            CellStyle valueStyle = workbook.createCellStyle();
            valueStyle.setDataFormat(workbook.createDataFormat().getFormat("@"));
            valueStyle.setVerticalAlignment(VerticalAlignment.TOP);

            CellStyle alternateStyle = workbook.createCellStyle();
            alternateStyle.cloneStyleFrom(valueStyle);
            alternateStyle.setFillForegroundColor(IndexedColors.PALE_BLUE.getIndex());
            alternateStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);

            Row header = sheet.createRow(0);
            header.setHeightInPoints(24);
            for (int column = 0; column < headers.length; column++) {
                Cell cell = header.createCell(column);
                cell.setCellValue(headers[column]);
                cell.setCellStyle(headerStyle);
                sheet.setColumnWidth(column, columnWidth(headers[column]));
            }

            int rowIndex = 1;
            for (T item : rows) {
                Row row = sheet.createRow(rowIndex);
                String[] fields = values.apply(item);
                for (int column = 0; column < headers.length; column++) {
                    Cell cell = row.createCell(column);
                    // String cells preserve full BigDecimal text and prevent exported content becoming formulas.
                    cell.setCellValue(fields[column] == null ? "" : fields[column]);
                    cell.setCellStyle((rowIndex & 1) == 0 ? alternateStyle : valueStyle);
                }
                rowIndex++;
            }
            sheet.setAutoFilter(new org.apache.poi.ss.util.CellRangeAddress(0, Math.max(0, rowIndex - 1), 0, headers.length - 1));
            workbook.write(output);
            return addDefaultCellStyle(output.toByteArray());
        } catch (IOException | RuntimeException e) {
            throw new BankException("Could not create the Excel report.", e);
        }
    }

    private byte[] addDefaultCellStyle(byte[] workbookBytes) throws IOException {
        // POI omits the optional named-style table; add Excel's Normal style for stricter spreadsheet readers.
        try (ZipInputStream input = new ZipInputStream(new ByteArrayInputStream(workbookBytes));
             ByteArrayOutputStream normalized = new ByteArrayOutputStream();
             ZipOutputStream output = new ZipOutputStream(normalized)) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                byte[] contents = input.readAllBytes();
                if ("xl/styles.xml".equals(entry.getName())) {
                    String styles = new String(contents, StandardCharsets.UTF_8);
                    if (!styles.contains("<cellStyles")) {
                        int closingTag = styles.lastIndexOf("</styleSheet>");
                        if (closingTag < 0) throw new IOException("Excel style table is incomplete.");
                        String defaultStyle = "<cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles>";
                        styles = styles.substring(0, closingTag) + defaultStyle + styles.substring(closingTag);
                        contents = styles.getBytes(StandardCharsets.UTF_8);
                    }
                }
                ZipEntry copy = new ZipEntry(entry.getName());
                if (entry.getTime() >= 0) copy.setTime(entry.getTime());
                output.putNextEntry(copy);
                output.write(contents);
                output.closeEntry();
                input.closeEntry();
            }
            output.finish();
            return normalized.toByteArray();
        }
    }

    private int columnWidth(String header) {
        return Math.min(48, Math.max(16, header.length() + 4)) * 256;
    }

    private String text(Object value) {
        return value == null ? "" : value.toString();
    }
}
