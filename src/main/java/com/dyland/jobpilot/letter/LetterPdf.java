package com.dyland.jobpilot.letter;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;

/** Writes a letter as a plain A4 PDF (sites like Atos only accept a file for the cover letter). */
public final class LetterPdf {

    private LetterPdf() {
    }

    /** Writes the letter into dir and returns the file, e.g. Lettre_Atos_1522.pdf. */
    public static Path write(Letter letter, Path dir) throws IOException {
        Files.createDirectories(dir);
        Path file = dir.resolve(fileName(letter));
        // CP1252 = Western European: é è à ç œ ñ ’ € are all covered.
        Font font = FontFactory.getFont(FontFactory.HELVETICA, BaseFont.CP1252, BaseFont.NOT_EMBEDDED, 11);
        Document doc = new Document(PageSize.A4, 64, 64, 64, 64);
        try (OutputStream out = Files.newOutputStream(file)) {
            PdfWriter.getInstance(doc, out);
            doc.open();
            for (String block : letter.getBody().strip().split("\\n\\s*\\n")) {
                Paragraph p = new Paragraph(14, block.strip(), font);   // single "\n" inside a block stays a line break
                p.setSpacingAfter(9);
                doc.add(p);
            }
            doc.close();
        } catch (DocumentException e) {
            throw new IOException("Could not write PDF " + file + ": " + e.getMessage(), e);
        }
        return file;
    }

    static String fileName(Letter letter) {
        String company = letter.getOffer().getCompany() == null ? "offre" : letter.getOffer().getCompany();
        String ascii = Normalizer.normalize(company, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .replaceAll("[^A-Za-z0-9]+", "_").replaceAll("^_|_$", "");
        return "Lettre_" + (ascii.isEmpty() ? "offre" : ascii) + "_" + letter.getOffer().getId() + ".pdf";
    }
}
