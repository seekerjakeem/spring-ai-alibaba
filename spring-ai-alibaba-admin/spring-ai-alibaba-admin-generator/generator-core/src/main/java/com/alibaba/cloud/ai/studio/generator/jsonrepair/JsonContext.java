/*
 * Copyright (c) 2023 Stefano Baccianella
 * Ported from json-repair 0.60.1 (https://github.com/mangiucugna/json_repair), json_repair/utils/json_context.py
 */
package com.alibaba.cloud.ai.studio.generator.jsonrepair;

import java.util.ArrayList;
import java.util.List;

/**
 * 对象成员解析用的上下文栈：记录当前身处"对象键 / 对象值 / 数组"中的哪一种，
 * 用来处理键或值缺少引号等特殊情况。
 *
 * @see json_context.py:32-78 JsonContext
 */
final class JsonContext {

	/** 上下文栈（self.context）。 */
	List<ContextValues> context = new ArrayList<>();

	/** 栈顶的上下文；栈空时为 null（self.current）。 */
	ContextValues current;

	/** 栈是否为空（self.empty）。 */
	boolean empty = true;

	/**
	 * 压入一个新的上下文值。
	 * @see json_context.py:41-53 JsonContext.set
	 */
	void set(ContextValues value) {
		this.context.add(value);
		this.current = value;
		this.empty = false;
	}

	/**
	 * 弹出最近的上下文值，current 回到新的栈顶；栈空时 current 置空、empty 置真
	 * （原版靠 try/except IndexError 兜住空栈，这里显式判断，行为一致）。
	 * @see json_context.py:55-67 JsonContext.reset
	 */
	void reset() {
		if (!this.context.isEmpty()) {
			this.context.remove(this.context.size() - 1);
		}
		if (this.context.isEmpty()) {
			this.current = null;
			this.empty = true;
		}
		else {
			this.current = this.context.get(this.context.size() - 1);
		}
	}

	/**
	 * 清空全部上下文。
	 * @see json_context.py:69-78 JsonContext.clear
	 */
	void clear() {
		this.context.clear();
		this.current = null;
		this.empty = true;
	}

}
