package postal;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public class PostalLabelLayout {
    public enum EnvelopeSize {
        SMALL, STANDARD, LARGE
    }

    public enum ElementType {
        SENDER_ADDRESS, RECIPIENT_ADDRESS, SENDER_CONTACT,
        RECIPIENT_CONTACT, HANDLING_NOTICE
    }

    public record AddressBlock(String name, String postalCode, String addressLine,
                               String detailLine) {
        public AddressBlock {
            Objects.requireNonNull(name);
            Objects.requireNonNull(postalCode);
            Objects.requireNonNull(addressLine);
            Objects.requireNonNull(detailLine);
        }

        public List<String> lines() {
            return List.of(name, postalCode, addressLine, detailLine);
        }
    }

    public record ContactArea(String phoneNumber, String emailAddress) {
        public ContactArea {
            Objects.requireNonNull(phoneNumber);
            Objects.requireNonNull(emailAddress);
        }

        public List<String> lines() {
            return List.of(phoneNumber, emailAddress);
        }
    }

    public record Position(double x, double y, double width, double height) {
    }

    public record Margins(double top, double right, double bottom, double left) {
    }

    public record PrinterSettings(String printerName, Margins margins) {
        public PrinterSettings {
            Objects.requireNonNull(printerName);
            Objects.requireNonNull(margins);
        }
    }

    public record PreviewElement(ElementType type, Position position, List<String> lines) {
        public PreviewElement {
            Objects.requireNonNull(type);
            Objects.requireNonNull(position);
            lines = List.copyOf(lines);
        }
    }

    public record PrintLayout(EnvelopeSize envelopeSize, String printerName,
                              Margins margins, List<PreviewElement> elements) {
        public PrintLayout {
            Objects.requireNonNull(envelopeSize);
            Objects.requireNonNull(printerName);
            Objects.requireNonNull(margins);
            elements = List.copyOf(elements);
        }
    }

    private AddressBlock senderAddress;
    private AddressBlock recipientAddress;
    private ContactArea senderContact;
    private ContactArea recipientContact;
    private String handlingNotice;
    private EnvelopeSize envelopeSize;
    private final Map<EnvelopeSize, Map<ElementType, Position>> positions;
    private final Map<String, PrinterSettings> printerSettings;

    public PostalLabelLayout(AddressBlock senderAddress, AddressBlock recipientAddress,
                             ContactArea senderContact, ContactArea recipientContact,
                             String handlingNotice, EnvelopeSize envelopeSize) {
        this.senderAddress = Objects.requireNonNull(senderAddress);
        this.recipientAddress = Objects.requireNonNull(recipientAddress);
        this.senderContact = Objects.requireNonNull(senderContact);
        this.recipientContact = Objects.requireNonNull(recipientContact);
        this.handlingNotice = Objects.requireNonNull(handlingNotice);
        this.envelopeSize = Objects.requireNonNull(envelopeSize);
        this.positions = new EnumMap<>(EnvelopeSize.class);
        this.printerSettings = new java.util.HashMap<>();
        for (EnvelopeSize size : EnvelopeSize.values()) {
            positions.put(size, new EnumMap<>(ElementType.class));
        }
    }

    public AddressBlock getSenderAddress() {
        return senderAddress;
    }

    public void setSenderAddress(AddressBlock senderAddress) {
        this.senderAddress = Objects.requireNonNull(senderAddress);
    }

    public AddressBlock getRecipientAddress() {
        return recipientAddress;
    }

    public void setRecipientAddress(AddressBlock recipientAddress) {
        this.recipientAddress = Objects.requireNonNull(recipientAddress);
    }

    public ContactArea getSenderContact() {
        return senderContact;
    }

    public void setSenderContact(ContactArea senderContact) {
        this.senderContact = Objects.requireNonNull(senderContact);
    }

    public ContactArea getRecipientContact() {
        return recipientContact;
    }

    public void setRecipientContact(ContactArea recipientContact) {
        this.recipientContact = Objects.requireNonNull(recipientContact);
    }

    public String getHandlingNotice() {
        return handlingNotice;
    }

    public void setHandlingNotice(String handlingNotice) {
        this.handlingNotice = Objects.requireNonNull(handlingNotice);
    }

    public EnvelopeSize getEnvelopeSize() {
        return envelopeSize;
    }

    public void setEnvelopeSize(EnvelopeSize envelopeSize) {
        this.envelopeSize = Objects.requireNonNull(envelopeSize);
    }

    public void setPosition(EnvelopeSize size, ElementType type, Position position) {
        positions.get(Objects.requireNonNull(size))
                .put(Objects.requireNonNull(type), Objects.requireNonNull(position));
    }

    public Position getPosition(EnvelopeSize size, ElementType type) {
        return positions.get(Objects.requireNonNull(size)).get(Objects.requireNonNull(type));
    }

    public Map<ElementType, Position> getPositions(EnvelopeSize size) {
        return Map.copyOf(positions.get(Objects.requireNonNull(size)));
    }

    public void setPrinterSettings(PrinterSettings settings) {
        Objects.requireNonNull(settings);
        printerSettings.put(settings.printerName(), settings);
    }

    public PrinterSettings getPrinterSettings(String printerName) {
        return printerSettings.get(Objects.requireNonNull(printerName));
    }

    public void removePrinterSettings(String printerName) {
        printerSettings.remove(Objects.requireNonNull(printerName));
    }

    public Map<String, PrinterSettings> getAllPrinterSettings() {
        return Map.copyOf(printerSettings);
    }

    public List<PreviewElement> createPreview() {
        List<PreviewElement> elements = new ArrayList<>();
        addElement(elements, ElementType.SENDER_ADDRESS, senderAddress.lines());
        addElement(elements, ElementType.RECIPIENT_ADDRESS, recipientAddress.lines());
        addElement(elements, ElementType.SENDER_CONTACT, senderContact.lines());
        addElement(elements, ElementType.RECIPIENT_CONTACT, recipientContact.lines());
        addElement(elements, ElementType.HANDLING_NOTICE, List.of(handlingNotice));
        return List.copyOf(elements);
    }

    private void addElement(List<PreviewElement> elements, ElementType type,
                            List<String> lines) {
        Position position = Objects.requireNonNull(getPosition(envelopeSize, type));
        elements.add(new PreviewElement(type, position, lines));
    }

    public PrintLayout createPrintLayout(String printerName) {
        PrinterSettings settings = Objects.requireNonNull(getPrinterSettings(printerName));
        Margins margins = settings.margins();
        List<PreviewElement> placedElements = new ArrayList<>();
        for (PreviewElement element : createPreview()) {
            Position position = element.position();
            Position placedPosition = new Position(position.x() + margins.left(),
                    position.y() + margins.top(), position.width(), position.height());
            placedElements.add(new PreviewElement(element.type(), placedPosition, element.lines()));
        }
        return new PrintLayout(envelopeSize, settings.printerName(), margins, placedElements);
    }
}
