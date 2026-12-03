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
package org.neo4j.ogm.quarkus.deployment;

import io.quarkus.arc.deployment.SyntheticBeanBuildItem;
import io.quarkus.core.Phase;
import io.quarkus.core.deployment.service.ServiceRegistrar;
import io.quarkus.deployment.IsLocalDevelopment;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.builditem.CombinedIndexBuildItem;
import io.quarkus.deployment.builditem.FeatureBuildItem;
import io.quarkus.deployment.builditem.GeneratedResourceBuildItem;
import io.quarkus.deployment.builditem.nativeimage.NativeImageResourceBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveClassBuildItem;
import io.quarkus.devjsonrpc.spi.JsonRPCProvidersBuildItem;
import io.quarkus.neo4j.runtime.Neo4jConfiguration;
import jakarta.inject.Singleton;
import org.neo4j.driver.Driver;
import org.neo4j.ogm.quarkus.runtime.Neo4jOgmBuiltTimeProperties;
import org.neo4j.ogm.quarkus.runtime.Neo4jOgmProperties;
import org.neo4j.ogm.quarkus.runtime.Neo4jOgmSupport;
import org.neo4j.ogm.quarkus.runtime.Neo4jOgmTools;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.DotName;
import org.neo4j.ogm.session.SessionFactory;

/**
 * Provides all build steps for creating a valid Neo4j-OGM {@link SessionFactory}.
 * @author Michael J. Simons
 */
public class Neo4jOgmProcessor {

	/**
	 * Needed for the Quarkus build step infrastructure.
	 */
	public Neo4jOgmProcessor() {
	}

	private static final String FEATURE_NAME = "neo4j-ogm";

	@BuildStep
	FeatureBuildItem feature() {
		return new FeatureBuildItem(FEATURE_NAME);
	}

	@BuildStep
	EntitiesBuildItem findAnnotatedClasses(CombinedIndexBuildItem indexBuildItem,
		Neo4jOgmBuiltTimeProperties buildTimeProperties)
		throws ClassNotFoundException {

		var classes = new TreeSet<Class<?>>(Comparator.comparing(Class::getName));
		var ccl = Thread.currentThread().getContextClassLoader();

		Predicate<DotName> packageFilter = buildTimeProperties.basePackages()
			.map(packages -> (Predicate<DotName>) (DotName n) -> packages.contains(n.packagePrefix()))
			.orElseGet(() -> (DotName n) -> true);

		var index = indexBuildItem.getIndex();

		var nodeEntity = DotName.createSimple("org.neo4j.ogm.annotation.NodeEntity");
		classes.addAll(load(packageFilter, ccl, index.getAnnotations(nodeEntity).stream().map(ai -> ai.target().asClass()).collect(Collectors.toList())));

		var relationshipEntity = DotName.createSimple("org.neo4j.ogm.annotation.RelationshipEntity");
		classes.addAll(load(packageFilter, ccl, index.getAnnotations(relationshipEntity).stream().map(ai -> ai.target().asClass()).collect(Collectors.toList())));

		return new EntitiesBuildItem(classes);
	}

	private Collection<Class<?>> load(Predicate<DotName> filter, ClassLoader classLoader, Collection<ClassInfo> candidates)
		throws ClassNotFoundException {

		var result = new ArrayList<Class<?>>(candidates.size());
		for (var classInfo : candidates) {
			if (filter.test(classInfo.name())) {
				result.add(classLoader.loadClass(classInfo.name().toString()));
			}
		}
		return result;
	}

	@BuildStep
	ReflectiveClassBuildItem registerAnnotatedClassesForReflection(EntitiesBuildItem entitiesBuildItem) {

		return ReflectiveClassBuildItem.builder(entitiesBuildItem.getValue().toArray(new Class<?>[0]))
			.constructors()
			.methods()
			.fields()
			.build();
	}

	@BuildStep
	ReflectiveClassBuildItem registerNativeTypes() throws ClassNotFoundException {

		var typeSystem = Class.forName("org.neo4j.ogm.drivers.bolt.types.BoltNativeTypes", false, Thread.currentThread().getContextClassLoader());
		return ReflectiveClassBuildItem.builder(typeSystem)
			.constructors()
			.build();
	}

	@BuildStep
	void createOGMIndex(EntitiesBuildItem entitiesBuildItem,
		BuildProducer<GeneratedResourceBuildItem> resourceProducer) {

		entitiesBuildItem.getValue().stream()
			.collect(Collectors.groupingBy(Class::getPackageName))
			.forEach((p, cl) -> {
				try (var os = new ByteArrayOutputStream()) {
					try (var w = new OutputStreamWriter(os, StandardCharsets.UTF_8)) {
						for (Class<?> implName : cl) {
							w.write(implName.getName());
							w.write(System.lineSeparator());
						}
						w.flush();
					}
					resourceProducer.produce(new GeneratedResourceBuildItem(packageAsIndexEntry(p), os.toByteArray()));

				} catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			});
	}

	@BuildStep
	NativeImageResourceBuildItem addIndizesToNativeImage(EntitiesBuildItem entitiesBuildItem) {

		var allGeneratedResources = entitiesBuildItem.getValue()
			.stream()
			.map(Class::getPackageName)
			.distinct()
			.map(Neo4jOgmProcessor::packageAsIndexEntry)
			.collect(Collectors.toList());

		return new NativeImageResourceBuildItem(allGeneratedResources);
	}

	static String packageAsIndexEntry(String p) {
		return "META-INF/resources/" + p.replace(".", "/") + "/neo4j-ogm.index";
	}

	@BuildStep(onlyIf = IsLocalDevelopment.class)
	JsonRPCProvidersBuildItem entityService() {
		return new JsonRPCProvidersBuildItem(Neo4jOgmTools.class);
	}

	@BuildStep
	void createSessionFactory(ServiceRegistrar reg,
		BuildProducer<SyntheticBeanBuildItem> syntheticBeans,
		Neo4jOgmBuiltTimeProperties buildTimeProperties,
		EntitiesBuildItem allClasses
	) {

		var allPackages = allClasses.getValue().stream().map(Class::getPackageName)
			.distinct().toList();

		if (allPackages.isEmpty() && buildTimeProperties.basePackages().isPresent()) {
			allPackages = List.copyOf(buildTimeProperties.basePackages().get());
		}

		// Captured by the service lambda below, therefore must be effectively final and immutable
		var packages = allPackages;

		// The session factory is a client to an external data system, building on top of the Neo4j driver, so it
		// belongs to the DATA phase, which also makes it available to INIT services such as migrations
		reg.forService(SessionFactory.class)
			.atPhase(Phase.DATA)
			.require(Neo4jConfiguration.class)
			.require(Neo4jOgmProperties.class)
			.require(Driver.class)
			.onStart((ctx, neo4jConfiguration, ogmProperties, driver) -> Neo4jOgmSupport.initializeSessionFactory(ctx, neo4jConfiguration, ogmProperties, driver, packages));

		// The service value is handed out exactly once, so the bean must not be dependent-scoped
		syntheticBeans.produce(SyntheticBeanBuildItem.configure(SessionFactory.class)
			.scope(Singleton.class)
			.serviceValue(SessionFactory.class)
			.setRuntimeInit()
			.done());
	}
}
