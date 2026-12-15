package org.byteora.kyra.orm.dynamic;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

final class ExpressionEvaluator {
    private ExpressionEvaluator() {
    }

    static CompiledExpression compile(String expression) {
        Parser parser = new Parser(tokenize(expression));
        return parser.parseExpression();
    }

    static boolean toBoolean(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Boolean booleanValue) {
            return booleanValue;
        }
        if (value instanceof Number number) {
            return compareNumbers(number, 0L) != 0;
        }
        if (value instanceof CharSequence sequence) {
            return !sequence.isEmpty();
        }
        if (value instanceof Iterable<?> iterable) {
            return iterable.iterator().hasNext();
        }
        if (value instanceof Map<?, ?> map) {
            return !map.isEmpty();
        }
        if (value.getClass().isArray()) {
            return Array.getLength(value) != 0;
        }
        return true;
    }

    static boolean equalsValue(Object left, Object right) {
        if (left instanceof Number leftNumber && right instanceof Number rightNumber) {
            return compareNumbers(leftNumber, rightNumber) == 0;
        }
        return Objects.equals(left, right);
    }

    private static boolean smallInteger(Number n) {
        return n instanceof Long || n instanceof Integer || n instanceof Short || n instanceof Byte;
    }

    private static BigInteger integer(Number n) {
        return n instanceof BigInteger i ? i : BigInteger.valueOf(n.longValue());
    }

    private static BigDecimal decimal(Number n) {
        if (n instanceof BigDecimal d) return d;
        if (n instanceof BigInteger i) return new BigDecimal(i);
        return smallInteger(n) ? BigDecimal.valueOf(n.longValue()) : new BigDecimal(n.toString());
    }

    private static int compareNumbers(Number left, Number right) {
        if (smallInteger(left) && smallInteger(right)) {
            return Long.compare(left.longValue(), right.longValue());
        }
        return decimal(left).compareTo(decimal(right));
    }

    private static Number literalNumber(String text) {
        if (text.contains(".") || text.contains("e") || text.contains("E")) return new BigDecimal(text);
        try {
            return Long.valueOf(text);
        } catch (NumberFormatException outsideLong) {
            return new BigInteger(text);
        }
    }

    private static boolean compare(Object left, Object right, String operator) {
        if (left == null || right == null) {
            return false;
        }
        int value;
        if (left instanceof Number leftNumber && right instanceof Number rightNumber) {
            value = compareNumbers(leftNumber, rightNumber);
        } else if (left instanceof Comparable<?> comparable && left.getClass().isInstance(right)) {
            @SuppressWarnings("unchecked")
            Comparable<Object> cast = (Comparable<Object>) comparable;
            value = cast.compareTo(right);
        } else {
            value = String.valueOf(left).compareTo(String.valueOf(right));
        }
        return switch (operator) {
            case ">" -> value > 0;
            case ">=" -> value >= 0;
            case "<" -> value < 0;
            case "<=" -> value <= 0;
            default -> throw new IllegalStateException("Unexpected operator: " + operator);
        };
    }

    private static Object additive(Object left, Object right, boolean subtract) {
        if (!(left instanceof Number a) || !(right instanceof Number b)) {
            if (subtract) throw new IllegalArgumentException("Subtraction requires numeric operands");
            return String.valueOf(left) + right;
        }
        if (smallInteger(a) && smallInteger(b)) {
            try {
                return subtract ? Math.subtractExact(a.longValue(), b.longValue())
                        : Math.addExact(a.longValue(), b.longValue());
            } catch (ArithmeticException overflow) {
                // Both operands are integral; continue with the exact BigInteger operation.
            }
        }
        if ((a instanceof BigInteger || smallInteger(a)) && (b instanceof BigInteger || smallInteger(b))) {
            return subtract ? integer(a).subtract(integer(b)) : integer(a).add(integer(b));
        }
        return subtract ? decimal(a).subtract(decimal(b)) : decimal(a).add(decimal(b));
    }

    private static List<Token> tokenize(String expression) {
        List<Token> tokens = new ArrayList<>();
        int index = 0;
        while (index < expression.length()) {
            char current = expression.charAt(index);
            if (Character.isWhitespace(current)) {
                index++;
                continue;
            }
            if (current == '(' || current == ')' || current == '+' || current == '-') {
                tokens.add(new Token(String.valueOf(current), String.valueOf(current)));
                index++;
                continue;
            }
            if (current == '!' && peek(expression, index + 1) != '=') {
                tokens.add(new Token("!", "!"));
                index++;
                continue;
            }
            if ((current == '!' || current == '=' || current == '>' || current == '<') && peek(expression, index + 1) == '=') {
                tokens.add(new Token("op", expression.substring(index, index + 2)));
                index += 2;
                continue;
            }
            if (current == '>' || current == '<') {
                tokens.add(new Token("op", String.valueOf(current)));
                index++;
                continue;
            }
            if (current == '\'' || current == '"') {
                int end = index + 1;
                StringBuilder value = new StringBuilder();
                while (end < expression.length()) {
                    char ch = expression.charAt(end);
                    if (ch == '\\' && end + 1 < expression.length()) {
                        value.append(expression.charAt(end + 1));
                        end += 2;
                        continue;
                    }
                    if (ch == current) {
                        break;
                    }
                    value.append(ch);
                    end++;
                }
                if (end >= expression.length()) {
                    throw new IllegalArgumentException("Unclosed string in expression: " + expression);
                }
                tokens.add(new Token("string", value.toString()));
                index = end + 1;
                continue;
            }
            if (Character.isDigit(current) || current == '.' && Character.isDigit(peek(expression, index + 1))) {
                int end = index;
                while (Character.isDigit(peek(expression, end))) end++;
                if (peek(expression, end) == '.') {
                    end++;
                    while (Character.isDigit(peek(expression, end))) end++;
                }
                if (peek(expression, end) == 'e' || peek(expression, end) == 'E') {
                    end++;
                    if (peek(expression, end) == '+' || peek(expression, end) == '-') end++;
                    if (!Character.isDigit(peek(expression, end))) {
                        throw new IllegalArgumentException("Missing exponent digits in expression: " + expression);
                    }
                    while (Character.isDigit(peek(expression, end))) end++;
                }
                tokens.add(new Token("number", expression.substring(index, end)));
                index = end;
                continue;
            }
            int end = index + 1;
            while (end < expression.length()) {
                char ch = expression.charAt(end);
                if (Character.isWhitespace(ch) || "()+-!=><'\"".indexOf(ch) >= 0) {
                    break;
                }
                end++;
            }
            String word = expression.substring(index, end);
            String lower = word.toLowerCase(Locale.ROOT);
            if ("and".equals(lower) || "or".equals(lower) || "not".equals(lower)) {
                tokens.add(new Token(lower, lower));
            } else if ("null".equals(lower) || "true".equals(lower) || "false".equals(lower)) {
                tokens.add(new Token("literal", lower));
            } else {
                tokens.add(new Token("identifier", word));
            }
            index = end;
        }
        tokens.add(new Token("eof", ""));
        return tokens;
    }

    private static char peek(String expression, int index) {
        return index >= expression.length() ? '\0' : expression.charAt(index);
    }

    private record Token(String type, String value) {
    }

    private static final class Parser {
        private final List<Token> tokens;
        private int index;

        private Parser(List<Token> tokens) {
            this.tokens = tokens;
        }

        private CompiledExpression parseExpression() {
            CompiledExpression value = parseOr();
            expect("eof");
            return value;
        }

        private CompiledExpression parseOr() {
            CompiledExpression left = parseAnd();
            while (match("or")) {
                CompiledExpression right = parseAnd();
                left = new OrExpr(left, right);
            }
            return left;
        }

        private CompiledExpression parseAnd() {
            CompiledExpression left = parseEquality();
            while (match("and")) {
                CompiledExpression right = parseEquality();
                left = new AndExpr(left, right);
            }
            return left;
        }

        private CompiledExpression parseEquality() {
            CompiledExpression left = parseComparison();
            while (peekType("op") && ("==".equals(peek().value) || "!=".equals(peek().value))) {
                String operator = advance().value;
                CompiledExpression right = parseComparison();
                left = new EqualityExpr(left, right, "!=".equals(operator));
            }
            return left;
        }

        private CompiledExpression parseComparison() {
            CompiledExpression left = parseAdditive();
            while (peekType("op") && (">".equals(peek().value) || ">=".equals(peek().value) || "<".equals(peek().value) || "<=".equals(peek().value))) {
                String operator = advance().value;
                CompiledExpression right = parseAdditive();
                left = new ComparisonExpr(left, right, operator);
            }
            return left;
        }

        private CompiledExpression parseAdditive() {
            CompiledExpression left = parseUnary();
            while (peekType("+") || peekType("-")) {
                boolean subtract = advance().type.equals("-");
                CompiledExpression right = parseUnary();
                left = new AdditiveExpr(left, right, subtract);
            }
            return left;
        }

        private CompiledExpression parseUnary() {
            if (match("!") || match("not")) {
                return new NotExpr(parseUnary());
            }
            if (peekType("-") || peekType("+")) {
                String sign = advance().type;
                // Parse the sign with the literal so Long.MIN_VALUE stays a Long.
                if (peekType("number")) return new LiteralExpr(literalNumber(sign + advance().value));
                return new SignedExpr(parseUnary(), sign.equals("-"));
            }
            return parsePrimary();
        }

        private CompiledExpression parsePrimary() {
            if (match("(")) {
                CompiledExpression value = parseOr();
                expect(")");
                return value;
            }
            Token token = advance();
            return switch (token.type) {
                case "string" -> new LiteralExpr(token.value);
                case "number" -> new LiteralExpr(literalNumber(token.value));
                case "literal" -> switch (token.value) {
                    case "null" -> new LiteralExpr(null);
                    case "true" -> new LiteralExpr(Boolean.TRUE);
                    case "false" -> new LiteralExpr(Boolean.FALSE);
                    default -> throw new IllegalStateException("Unexpected literal: " + token.value);
                };
                case "identifier" -> {
                    if (match("(")) {
                        if (match(")")) {
                            yield new ZeroArgFunctionExpr(token.value);
                        }
                        CompiledExpression argument = parseOr();
                        expect(")");
                        yield new OneArgFunctionExpr(token.value, argument);
                    }
                    yield new IdentifierExpr(token.value);
                }
                default -> throw new IllegalArgumentException("Unexpected token '" + token.value + "' in expression");
            };
        }

        private boolean match(String type) {
            if (peekType(type)) {
                index++;
                return true;
            }
            return false;
        }

        private Token expect(String type) {
            Token token = advance();
            if (!type.equals(token.type)) {
                throw new IllegalArgumentException("Expected " + type + " but found " + token.value);
            }
            return token;
        }

        private Token advance() {
            return tokens.get(index++);
        }

        private Token peek() {
            return tokens.get(index);
        }

        private boolean peekType(String type) {
            return type.equals(peek().type);
        }
    }

    private record LiteralExpr(Object value) implements CompiledExpression {
        @Override
        public Object evaluate(DynamicSqlContext context) {
            return value;
        }
    }

    private record IdentifierExpr(String name) implements CompiledExpression {
        @Override
        public Object evaluate(DynamicSqlContext context) {
            return context.resolveValue(name);
        }
    }

    private record ZeroArgFunctionExpr(String name) implements CompiledExpression {
        @Override
        public Object evaluate(DynamicSqlContext context) {
            return context.resolveValue(name + "()");
        }
    }

    private record OneArgFunctionExpr(String name, CompiledExpression argument) implements CompiledExpression {
        @Override
        public Object evaluate(DynamicSqlContext context) {
            return context.resolveFunction(name, argument.evaluate(context));
        }
    }

    private record NotExpr(CompiledExpression operand) implements CompiledExpression {
        @Override
        public Object evaluate(DynamicSqlContext context) {
            return !toBoolean(operand.evaluate(context));
        }
    }

    private record AndExpr(CompiledExpression left, CompiledExpression right) implements CompiledExpression {
        @Override
        public Object evaluate(DynamicSqlContext context) {
            return toBoolean(left.evaluate(context)) && toBoolean(right.evaluate(context));
        }
    }

    private record OrExpr(CompiledExpression left, CompiledExpression right) implements CompiledExpression {
        @Override
        public Object evaluate(DynamicSqlContext context) {
            return toBoolean(left.evaluate(context)) || toBoolean(right.evaluate(context));
        }
    }

    private record EqualityExpr(CompiledExpression left, CompiledExpression right, boolean negate) implements CompiledExpression {
        @Override
        public Object evaluate(DynamicSqlContext context) {
            boolean result = equalsValue(left.evaluate(context), right.evaluate(context));
            return negate ? !result : result;
        }
    }

    private record ComparisonExpr(CompiledExpression left, CompiledExpression right, String operator) implements CompiledExpression {
        @Override
        public Object evaluate(DynamicSqlContext context) {
            return compare(left.evaluate(context), right.evaluate(context), operator);
        }
    }

    private record SignedExpr(CompiledExpression operand, boolean negative) implements CompiledExpression {
        @Override
        public Object evaluate(DynamicSqlContext context) {
            if (!(operand.evaluate(context) instanceof Number value)) {
                throw new IllegalArgumentException("Unary sign requires a number");
            }
            return negative ? additive(0L, value, true) : value;
        }
    }

    private record AdditiveExpr(CompiledExpression left, CompiledExpression right, boolean subtract) implements CompiledExpression {
        @Override
        public Object evaluate(DynamicSqlContext context) {
            return additive(left.evaluate(context), right.evaluate(context), subtract);
        }
    }
}
