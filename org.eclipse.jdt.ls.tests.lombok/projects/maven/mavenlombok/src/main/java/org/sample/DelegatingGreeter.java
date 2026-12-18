package org.sample;

import lombok.experimental.Delegate;

public class DelegatingGreeter implements Greeter {
	@Delegate(types = Greeter.class)
	private final Greeter greeter;

	public DelegatingGreeter(Greeter greeter) {
		this.greeter = greeter;
	}
}