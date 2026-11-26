package dev.romulus_lanceues.util;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public final class MessageSplitter {

    public static final int DEFAULT_MAX_CHUNKS = 3;
    public static final String TRUNCATION_SUFFIX = "... [response truncated]";
    private static final Pattern PARAGRAPH_BREAK = Pattern.compile("(?>\\R)[ \\t]*\\R");
    private static final Pattern CODE_FENCE = Pattern.compile("(?m)^ {0,3}(`{3,})([^`\\r\\n]*)(?:\\r?\\n|\\z)");

    private MessageSplitter() {
        // Pure utility class
    }

    public static List<String> split(String text, int maxLength) {
        return split(text, maxLength, DEFAULT_MAX_CHUNKS);
    }

    public static List<String> split(String text, int maxLength, int maxChunks) {
        return split(text, maxLength, maxChunks, false);
    }

    public static List<String> splitPreferParagraphs(String text, int maxLength) {
        if (text == null || text.isEmpty() || maxLength <= 0) {
            return split(text, maxLength, DEFAULT_MAX_CHUNKS, true);
        }
        List<CodeBlock> blocks = findCodeBlocks(text, maxLength);
        return blocks.isEmpty()
                ? split(text, maxLength, DEFAULT_MAX_CHUNKS, true)
                : splitFencedMarkdown(text, maxLength, blocks);
    }

    private static List<CodeBlock> findCodeBlocks(String text, int maxLength) {
        List<CodeBlock> blocks = new ArrayList<>();
        var fences = CODE_FENCE.matcher(text);
        CodeBlock open = null;
        while (fences.find()) {
            String marker = fences.group(1);
            if (open == null) {
                String opening = fences.group();
                String closing = "\n" + marker;
                if (fences.end() < text.length() && opening.length() + closing.length() + 2 <= maxLength) {
                    open = new CodeBlock(fences.start(), fences.end(), text.length(), text.length(), opening, closing);
                }
            } else if (marker.length() >= open.closing().length() - 1 && fences.group(2).isBlank()) {
                blocks.add(new CodeBlock(open.start(), open.bodyStart(), fences.start(), fences.end(2),
                        open.opening(), open.closing()));
                open = null;
            }
        }
        if (open != null) {
            blocks.add(open);
        }
        return blocks;
    }

    private static List<String> splitFencedMarkdown(String text, int maxLength, List<CodeBlock> blocks) {
        List<String> chunks = new ArrayList<>();
        int start = 0;
        while (start < text.length() && chunks.size() < DEFAULT_MAX_CHUNKS) {
            Chunk chunk = markdownChunk(text, start, maxLength, blocks, true);
            if (chunks.size() == DEFAULT_MAX_CHUNKS - 1 && chunk.nextStart() < text.length()) {
                String notice = "\n" + TRUNCATION_SUFFIX;
                if (maxLength > notice.length()) {
                    Chunk shortened = markdownChunk(text, start, maxLength - notice.length(), blocks, false);
                    chunks.add(shortened.text().isEmpty() ? TRUNCATION_SUFFIX : shortened.text() + notice);
                    break;
                }
            }
            if (!chunk.text().isEmpty()) {
                chunks.add(chunk.text());
            }
            if (chunk.nextStart() <= start) {
                break;
            }
            start = chunk.nextStart();
        }
        return chunks;
    }

    private static Chunk markdownChunk(String text, int start, int maxLength, List<CodeBlock> blocks,
                                       boolean moveWholeBlocks) {
        CodeBlock continued = blockAt(blocks, start);
        String prefix = continued == null ? "" : continued.opening();
        int available = maxLength - prefix.length();
        if (available <= 0) {
            return new Chunk("", start);
        }
        int limit = start + available;
        int end = Math.min(limit, text.length());
        CodeBlock crossing = blockAt(blocks, end);
        if (crossing != null) {
            return splitCodeBlock(text, start, limit, prefix, crossing, blocks, maxLength, moveWholeBlocks);
        }
        if (end < text.length()) {
            end = findSplitIndex(text, start, available, true);
            CodeBlock selected = blockAt(blocks, end);
            if (selected != null) {
                // The closing fence fits, so include it even if a prose break was chosen inside the block.
                end = selected.end();
            }
        }
        return new Chunk(prefix + text.substring(start, end).stripTrailing(), nextProseStart(text, end, blocks));
    }

    private static Chunk splitCodeBlock(String text, int start, int limit, String prefix, CodeBlock block,
                                        List<CodeBlock> blocks, int maxLength, boolean moveWholeBlocks) {
        int codeStart = Math.max(start, block.bodyStart());
        int end = Math.min(block.bodyEnd(), limit - block.closing().length());
        if (end > codeStart && end < block.bodyEnd()) {
            int afterNewline = text.lastIndexOf('\n', end - 1) + 1;
            if (afterNewline > codeStart) {
                end = afterNewline;
            } else if (Character.isSurrogatePair(text.charAt(end - 1), text.charAt(end))
                    || (text.charAt(end - 1) == '\r' && text.charAt(end) == '\n')) {
                end--;
            }
        }
        boolean fitsOnFreshCard = block.renderedLength() <= maxLength;
        if (start < block.start() && (end <= codeStart || (moveWholeBlocks && fitsOnFreshCard))) {
            return new Chunk(prefix + text.substring(start, block.start()).stripTrailing(), block.start());
        }
        if (end <= codeStart) {
            return new Chunk("", start);
        }
        String closing = text.charAt(end - 1) == '\n' ? block.closing().substring(1) : block.closing();
        int next = end == block.bodyEnd() ? nextProseStart(text, block.end(), blocks) : end;
        return new Chunk(prefix + text.substring(start, end) + closing, next);
    }

    private static CodeBlock blockAt(List<CodeBlock> blocks, int position) {
        for (CodeBlock block : blocks) {
            if (position <= block.start()) {
                break;
            }
            if (position < block.end() || (position == block.end() && block.isUnclosed())) {
                return block;
            }
        }
        return null;
    }

    private static int nextProseStart(String text, int start, List<CodeBlock> blocks) {
        int end = text.length();
        for (CodeBlock block : blocks) {
            if (block.start() >= start) {
                end = block.start();
                break;
            }
        }
        while (start < end && Character.isWhitespace(text.charAt(start))) {
            start++;
        }
        return start;
    }

    private record Chunk(String text, int nextStart) {}

    private record CodeBlock(int start, int bodyStart, int bodyEnd, int end, String opening, String closing) {
        boolean isUnclosed() {
            return bodyEnd == end;
        }

        int renderedLength() {
            return end - start + (isUnclosed() ? closing.length() : 0);
        }
    }

    private static List<String> split(String text, int maxLength, int maxChunks, boolean preferParagraphs) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        if (maxLength <= 0) {
            throw new IllegalArgumentException("maxLength must be positive");
        }
        if (maxChunks <= 0) {
            throw new IllegalArgumentException("maxChunks must be positive");
        }

        List<String> chunks = new ArrayList<>();
        int currentStart = 0;
        int totalLength = text.length();

        while (currentStart < totalLength && chunks.size() < maxChunks) {
            int remaining = totalLength - currentStart;
            boolean isLastAllowedChunk = (chunks.size() == maxChunks - 1);

            if (isLastAllowedChunk) {
                if (remaining <= maxLength) {
                    chunks.add(text.substring(currentStart));
                } else {
                    int allowedContentLength = maxLength - TRUNCATION_SUFFIX.length();
                    if (allowedContentLength <= 0) {
                        chunks.add(text.substring(currentStart, currentStart + maxLength));
                    } else {
                        int splitIndex = findSplitIndex(text, currentStart, allowedContentLength, preferParagraphs);
                        String truncated = text.substring(currentStart, splitIndex).stripTrailing() + TRUNCATION_SUFFIX;
                        chunks.add(truncated);
                    }
                }
                break;
            } else {
                if (remaining <= maxLength) {
                    chunks.add(text.substring(currentStart));
                    break;
                }

                int splitIndex = findSplitIndex(text, currentStart, maxLength, preferParagraphs);
                chunks.add(text.substring(currentStart, splitIndex).stripTrailing());
                currentStart = splitIndex;
                while (currentStart < totalLength && Character.isWhitespace(text.charAt(currentStart))) {
                    currentStart++;
                }
            }
        }

        return chunks;
    }

    private static int findSplitIndex(String text, int start, int maxLen, boolean preferParagraphs) {
        int candidateEnd = start + maxLen;
        if (candidateEnd >= text.length()) {
            return text.length();
        }

        // Prefer a recent break so a short opening paragraph doesn't consume a whole card.
        int earliestBreak = start + (preferParagraphs ? Math.max(1, maxLen / 2) : 1);
        if (preferParagraphs) {
            var breaks = PARAGRAPH_BREAK.matcher(text).region(earliestBreak, candidateEnd + 1);
            int lastParagraph = -1;
            while (breaks.find()) {
                lastParagraph = breaks.start();
            }
            if (lastParagraph >= earliestBreak) {
                return lastParagraph;
            }
        }

        int lastNewline = text.lastIndexOf('\n', candidateEnd - 1);
        if (lastNewline >= earliestBreak) {
            return lastNewline;
        }

        // Try to split on whitespace / space next
        int lastSpace = text.lastIndexOf(' ', candidateEnd - 1);
        if (lastSpace >= earliestBreak) {
            return lastSpace;
        }

        if (preferParagraphs && maxLen > 1 && Character.isSurrogatePair(
                text.charAt(candidateEnd - 1), text.charAt(candidateEnd))) {
            return candidateEnd - 1;
        }
        return candidateEnd;
    }
}
