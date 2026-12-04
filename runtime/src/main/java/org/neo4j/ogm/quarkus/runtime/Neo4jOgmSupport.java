/*
 * Copyright 2022-2026 the original author or authors.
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
package org.neo4j.ogm.quarkus.runtime;

import java.util.List;

import io.quarkus.core.StartContext;
import io.quarkus.neo4j.runtime.Neo4jConfiguration;

import org.neo4j.driver.Driver;
import org.neo4j.ogm.config.Configuration;
import org.neo4j.ogm.drivers.bolt.driver.BoltDriver;
import org.neo4j.ogm.session.SessionFactory;

/**
 * Runtime support for all things OGM. The static methods in here are invoked from the services registered by the
 * deployment processor.
 *
 * @author Michael J. Simons
 */
public final class Neo4jOgmSupport {

	private Neo4jOgmSupport() {
	}

	/**
	 * Initializes a custom Neo4j-OGM session factory
	 *
	 * @param context            The start context of the service, used to register closing the session factory
	 * @param neo4jConfiguration The configuration of the Neo4j driver extension
	 * @param ogmProperties      The runtime configuration of this extension
	 * @param driver             The required java driver
	 * @param allPackages        the list of packages already discovered
	 * @return A session factory
	 */
	public static SessionFactory initializeSessionFactory(
		StartContext context,
		Neo4jConfiguration neo4jConfiguration,
		Neo4jOgmProperties ogmProperties,
		Driver driver,
		List<String> allPackages) {

		var packages = allPackages.toArray(String[]::new);
		var builder = new Configuration.Builder()
			// Actually not needed for the driver to work, but required for the config not to stumble upon null
			.uri(neo4jConfiguration.uri());

		ogmProperties.database().ifPresent(builder::database);
		if (ogmProperties.useNativeTypes()) {
			builder.useNativeTypes();
		}
		if (ogmProperties.useStrictQuerying()) {
			builder.strictQuerying();
		}
		builder.withBasePackages(packages);

		var ogmDriver = createConfigurableDriver(driver);
		ogmDriver.configure(builder.build());
		var sessionFactory = new SessionFactory(ogmDriver, packages);
		// Services are stopped in reverse dependency order, so this runs before the Neo4j driver is closed
		context.onStop(sessionFactory::close);
		return sessionFactory;
	}

	/**
	 * Creates a configurable driver delegating to a bolt driver instance, that does not close itself on reconfiguring.
	 *
	 * @param driver the actual java driver (low level connectivity)
	 * @return an OGM driver.
	 */
	private static org.neo4j.ogm.driver.Driver createConfigurableDriver(Driver driver) {
		return new BoltDriver(driver) {

			@Override
			public synchronized void close() {
				// We must prevent the bolt driver from closing the driver bean
			}
		};
	}
}
