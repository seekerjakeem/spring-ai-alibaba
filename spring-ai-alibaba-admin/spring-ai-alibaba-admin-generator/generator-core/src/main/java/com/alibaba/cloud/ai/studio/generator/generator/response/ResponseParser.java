/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.alibaba.cloud.ai.studio.generator.generator.response;

import java.util.Locale;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.alibaba.cloud.ai.studio.generator.generator.text.PyText;
import com.alibaba.cloud.ai.studio.generator.jsonrepair.JsonRepair;

/**
 * 把模型回复变成 JSON 树：先剥掉开头的推理信封（{@code <think>…</think>}），再交给
 * {@link JsonRepair#loads(String)} 修复。
 *
 * <p>
 * 对应 Dify 的 {@code parse_workflow_generator_response}。两条原版行为必须原样保留：
 * <ul>
 * <li>只吃掉<b>开头</b>的信封：整体套用 {@code split_reasoning} 会把 JSON 字符串里的字面量
 * {@code <think>…</think>} 也一起删掉；</li>
 * <li>"已认出的未闭合信封"等于没有回答：返回空串，让修复器把它变成非对象 JSON，
 * 由调用方的重试预算去处理（任务 4 的纠正重试）。</li>
 * </ul>
 *
 * <p>
 * 空白的判定走 {@link PyText}（Python 的 {@code str.lstrip()} 语义），不是 {@link String#strip()}：
 * 响应以不换行空格 U+00A0 开头时，Java 的 {@code strip()} 不会去掉它，下一轮
 * {@code <think} 前缀判定就失败，信封被当成正文交给修复器。
 *
 * <p>
 * 保密：本类不写日志、异常里不夹带被拒绝的响应原文（解析失败由调用方按异常类名上报）。
 *
 * @see dify/api/services/workflow_generator_response.py:13-35 parse_workflow_generator_response
 * @see graphon/nodes/llm/reasoning.py:172-202 split_reasoning
 */
public final class ResponseParser {

	/**
	 * Python 正则里 <b>Unicode 模式</b>下 {@code \s} 的等价字符类（不含最外层的方括号）。
	 *
	 * <p>
	 * 只用反斜杠转义，不把真实字符写进源码：U+00A0、U+2007 这些字符肉眼与普通空格无异，
	 * 一旦被编辑器或复制粘贴换成 ASCII 空格就很难发现（Java 编译器把这种空白也算作分词前的空白，
	 * 不会报错）。
	 *
	 * <p>
	 * 内容是 {@code [\t\n\u000B\f\r\u001c-\u001f \u0085\u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000]}，
	 * 逐个列出是为了排除 {@code \u180e}（蒙古文元音分隔符，Unicode 6.3 起不再是空白，Python 的 {@code \s}
	 * 已不认它，而 Java 的 {@link Character#isWhitespace(int)} 反例正是它）。
	 *
	 * <p>
	 * <b>为什么不直接用 Java 的 {@code \s}</b>：Java 默认（非 {@code UNICODE_CHARACTER_CLASS}）的
	 * {@code \s} 只等于 {@code [ \t\n\x0B\f\r]}，漏掉 U+00A0 等；而 {@code UNICODE_CHARACTER_CLASS}
	 * 会同时改变 {@code \w}、{@code \b}、{@code \d} 等其余类别的含义，这里只需要空白一类。
	 * <b>为什么也不用 {@code (?U)} 配 {@code \s}</b>：同理，一个标志会波及模式里所有其它类的语义。
	 *
	 * <p>
	 * Python 的模式是 {@code str} 模式，其 {@code IGNORECASE} 是逐码点的简单 casefold。Java 的
	 * {@code CASE_INSENSITIVE} 单独用**不等价**：U+0130（{@code İ}）、U+0131（{@code ı}）与 U+212A
	 * （开尔文符号 {@code K}）这三个码点 Python 认、Java 不认（实测 {@code <thin\u212a>a</think>{"a": 1}}
	 * 原版能剥出正文，只给 {@code CASE_INSENSITIVE} 的版本剥不出来）。所以三个模式都加
	 * {@link Pattern#UNICODE_CASE}——它**只**影响大小写不敏感匹配，不改 {@code \w}、{@code \b}、
	 * {@code \d} 的语义（后者是 {@link Pattern#UNICODE_CHARACTER_CLASS} 的作用，本类没有用）。
	 * 三个模式里只有字面量、{@code .}、{@code [^<>]}、{@code [\s\S]} 与显式空白类，所以这个标志
	 * 是零代价的额外忠实度。
	 */
	private static final String PYTHON_SPACE = "\\t\\n\\u000B\\f\\r\\u001c-\\u001f \\u0085\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000";

	/** 大小写不敏感 + Unicode case folding，三个模式共用（见类首对 {@code UNICODE_CASE} 的说明）。 */
	private static final int CASE_INSENSITIVE_UNICODE = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

	/** {@code </think>} 的查找器，不分大小写（Dify 的 {@code _THINK_CLOSE_TAG_RE}，用到的是 {@code search}）。 */
	private static final Pattern THINK_CLOSE = Pattern.compile("</think>", CASE_INSENSITIVE_UNICODE);

	/**
	 * 完整的 {@code <think …>…</think>} 块：属性、大小写、跨行都认（graphon 的 {@code _THINK_PATTERN}，行 33-36）。
	 *
	 * <p>
	 * 标志用 {@link Pattern#CASE_INSENSITIVE} + {@link Pattern#DOTALL}：原版的 {@code re.IGNORECASE | re.DOTALL}。
	 * 跨行匹配靠 DOTALL（Python 的 {@code .} 默认就不匹配换行，只有 DOTALL 才跨行）；开头的空白类见
	 * {@link #PYTHON_SPACE}。
	 */
	private static final Pattern THINK_PATTERN = Pattern.compile(
			"<think(?:[" + PYTHON_SPACE + "][^<>]{0,512})?>(.*?)</think>",
			CASE_INSENSITIVE_UNICODE | Pattern.DOTALL);

	/**
	 * 尾部未闭合的 {@code <think …>} 块（graphon 的 {@code _THINK_OPEN_TRAILING_RE}，行 40-43）。
	 *
	 * <p>
	 * 原版只有 {@code re.IGNORECASE}，<b>没有</b> DOTALL：跨行靠 {@code [\s\S]} 而不是 {@code .}。
	 * 这里照抄：不给 {@code DOTALL}，内容用 {@code [\s\S]} + 每步否定前瞻，语义与原版一致。
	 */
	private static final Pattern THINK_OPEN_TRAILING = Pattern.compile(
			"<think(?:[" + PYTHON_SPACE + "][^<>]{0,512})?>(?:(?!</think>)[\\s\\S])*\\z",
			CASE_INSENSITIVE_UNICODE);

	/** 连续的空行折叠成一个（graphon 的 {@code re.sub(r"\n\s*\n", "\n\n", …)}）。 */
	private static final Pattern BLANK_LINE_RUN = Pattern.compile("\n[" + PYTHON_SPACE + "]*\n");

	private ResponseParser() {
	}

	/**
	 * 用 {@link JsonRepair#loads(String)} 解析模型回复。
	 *
	 * @param text 模型回复；{@code null} 按空串处理（Dify 侧拿到的是 {@code or ""} 之后的文本）
	 * @return 解析（或修复）后的值：{@code Map} / {@code List} / {@code String} / {@code Boolean} /
	 * {@code Double} / {@code Integer}·{@code Long}·{@code BigInteger} / {@code null}
	 */
	public static Object parse(String text) {
		return parse(text, JsonRepair::loads);
	}

	/**
	 * 用给定的解析函数解析模型回复（注入点：测试与任务 4 用它替换修复器）。
	 *
	 * <p>
	 * 先剥掉开头的推理信封，再把剥完的文本交给 {@code loader}——注入的解析函数只会看到正文，
	 * 不会看到任何信封内容。
	 *
	 * @param text 模型回复；{@code null} 按空串处理
	 * @param loader 解析函数，例如 {@link JsonRepair#loads(String)}；抛出的异常原样传给调用方
	 * @return {@code loader} 对剥离后文本的返回值
	 */
	public static Object parse(String text, Function<String, Object> loader) {
		return loader.apply(stripLeadingThinkEnvelopes(text));
	}

	/**
	 * 剥掉回复开头连续的 {@code <think>…</think>} 信封，返回正文。
	 *
	 * <p>
	 * 逐句对应原版：
	 * <pre>
	 * answer = text.lstrip()
	 * while answer.lower().startswith("&lt;think"):
	 *     closing_tag = 第一个 "&lt;/think&gt;"（不分大小写）
	 *     envelope = answer[: closing_tag.end()] if closing_tag else answer
	 *     clean_envelope, _ = split_reasoning(envelope, "separated")
	 *     if clean_envelope: break          # 原有机制没认出这是一个信封 → 整段保持原样
	 *     if closing_tag is None: answer = ""; break   # 未闭合的信封意味着没有回答
	 *     answer = answer[closing_tag.end() :].lstrip()
	 * </pre>
	 *
	 * <p>
	 * 注意"信封已闭合"与"没有回答"是两个不同分支：闭合信封剥掉后继续循环（下一个信封或正文），
	 * 未闭合信封直接返回空串。
	 *
	 * @param text 模型回复；{@code null} 按空串处理
	 * @return 剥完信封后的正文（原版本例上等同于 Dify 交给 {@code json_repair.loads} 的那段文本）
	 * @see dify/api/services/workflow_generator_response.py:22-34
	 */
	static String stripLeadingThinkEnvelopes(String text) {
		String answer = PyText.lstrip(text == null ? "" : text);
		while (answer.toLowerCase(Locale.ROOT).startsWith("<think")) {
			Matcher closing = THINK_CLOSE.matcher(answer);
			boolean closed = closing.find();
			// 原版：闭合标签存在时信封到 closing_tag.end() 为止，否则信封就是整段
			String envelope = closed ? answer.substring(0, closing.end()) : answer;
			if (!splitReasoningSeparated(envelope).isEmpty()) {
				// 原有机制没认出这是一个信封，整段保持原样交给修复器
				break;
			}
			if (!closed) {
				// 未闭合的信封意味着没有回答
				return "";
			}
			answer = PyText.lstrip(answer.substring(closing.end()));
		}
		return answer;
	}

	/**
	 * 只取 graphon {@code split_reasoning(text, "separated")} 的 {@code clean_text}（第二个返回值本设计不用）。
	 *
	 * <p>
	 * 逐句对应：
	 * <pre>
	 * clean_text = _THINK_PATTERN.sub("", text)              # 去掉全部完整块
	 * trailing = _THINK_OPEN_TRAILING_RE.search(clean_text)
	 * if trailing: clean_text = clean_text[: trailing.start()]  # 尾部未闭合块从起点截断
	 * clean_text = re.sub(r"\n\s*\n", "\n\n", clean_text).strip()
	 * </pre>
	 *
	 * <p>
	 * 第二个返回值（reasoning）这里不要：原版的调用方只看 {@code clean_text} 是否非空来判断
	 * "这是不是一个信封"，返回 reasoning 反而会多一次无用的 {@code strip}。
	 *
	 * @param text 待分离的文本；{@code null} 按空串处理
	 * @return 去掉推理块、折叠空行、两端 strip 之后的文本
	 * @see graphon/nodes/llm/reasoning.py:186-202 split_reasoning（separated 分支）
	 */
	static String splitReasoningSeparated(String text) {
		String source = text == null ? "" : text;
		String cleanText = THINK_PATTERN.matcher(source).replaceAll("");
		Matcher trailing = THINK_OPEN_TRAILING.matcher(cleanText);
		if (trailing.find()) {
			cleanText = cleanText.substring(0, trailing.start());
		}
		cleanText = BLANK_LINE_RUN.matcher(cleanText).replaceAll("\n\n");
		return PyText.strip(cleanText);
	}

}
