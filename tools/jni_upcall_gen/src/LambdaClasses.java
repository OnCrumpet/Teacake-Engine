// SPDX-License-Identifier: GPL-3.0-only
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Turns the lambdas and method references of a class into classes of their own, as D8 does for apps.
 *
 * dx leaves javac's invokedynamic alone, and the runtime then makes a java.lang.reflect.Proxy for each lambda: both
 * creating one and calling it go through reflection and take microseconds instead of nanoseconds. That is
 * noticeable in methods that run for each view or each drawing operation.
 */
class LambdaClasses {
	private static final String METAFACTORY = "java/lang/invoke/LambdaMetafactory";
	private static final int FLAG_SERIALIZABLE = 1, FLAG_MARKERS = 2, FLAG_BRIDGES = 4; // LambdaMetafactory

	private final ClassNode cn;
	private final Map<String, byte[]> classes = new TreeMap<>();
	private final List<MethodNode> accessors = new ArrayList<>();
	private final Set<MethodNode> opened = new LinkedHashSet<>();
	private int next = 0;

	private LambdaClasses(ClassNode cn) {
		this.cn = cn;
	}

	/** changes cn and returns the new classes by their internal names; empty if there was nothing to do */
	static Map<String, byte[]> convert(ClassNode cn) {
		LambdaClasses c = new LambdaClasses(cn);
		for (MethodNode m : cn.methods)
			for (AbstractInsnNode i : m.instructions.toArray())
				if (i instanceof InvokeDynamicInsnNode && ((InvokeDynamicInsnNode)i).bsm.getOwner().equals(METAFACTORY))
					m.instructions.set(i, c.lambda((InvokeDynamicInsnNode)i));
		cn.methods.addAll(c.accessors);
		for (MethodNode m : c.opened)
			c.open(m);
		return c.classes;
	}

	private boolean isInterface() {
		return (cn.access & Opcodes.ACC_INTERFACE) != 0;
	}

	/* A lambda's body is private, and its name (lambda$method$0) can occur in a subclass too: once it is not private
	 * any more, the subclass must not override it. */
	private void open(MethodNode m) {
		m.name = openName(m);
		m.access = m.access & ~Opcodes.ACC_PRIVATE | (isInterface() ? Opcodes.ACC_PUBLIC : 0);
	}

	private String openName(MethodNode m) {
		return m.name + "$" + cn.name.replace('/', '_');
	}

	private MethodNode method(String name, String desc) {
		for (MethodNode m : cn.methods)
			if (m.name.equals(name) && m.desc.equals(desc))
				return m;
		return null;
	}

	/** a method the new class may call in place of the one the lambda names */
	private Handle accessible(Handle impl) {
		if (!impl.getOwner().equals(cn.name))
			return impl;
		MethodNode m = method(impl.getName(), impl.getDesc());
		if (m == null || (m.access & Opcodes.ACC_PRIVATE) == 0)
			return impl;
		boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
		if (m.name.startsWith("lambda$") && (m.access & Opcodes.ACC_SYNTHETIC) != 0) {
			opened.add(m); // renamed at the end: other lambdas are looked up by the old name
			int tag = isStatic ? Opcodes.H_INVOKESTATIC : isInterface() ? Opcodes.H_INVOKEINTERFACE : Opcodes.H_INVOKEVIRTUAL;
			return new Handle(tag, cn.name, openName(m), m.desc, isInterface());
		}
		/* a private method or constructor of the class itself: through a static method beside it */
		List<Type> args = new ArrayList<>();
		if (impl.getTag() != Opcodes.H_INVOKESTATIC && impl.getTag() != Opcodes.H_NEWINVOKESPECIAL)
			args.add(Type.getObjectType(cn.name));
		args.addAll(List.of(Type.getArgumentTypes(impl.getDesc())));
		Type ret = impl.getTag() == Opcodes.H_NEWINVOKESPECIAL ? Type.getObjectType(cn.name) : Type.getReturnType(impl.getDesc());
		String desc = Type.getMethodDescriptor(ret, args.toArray(new Type[0]));
		MethodNode a = new MethodNode(Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC | (isInterface() ? Opcodes.ACC_PUBLIC : 0),
		                              "lambda$access$" + accessors.size(), desc, null, null);
		a.visitCode();
		if (impl.getTag() == Opcodes.H_NEWINVOKESPECIAL) {
			a.visitTypeInsn(Opcodes.NEW, cn.name);
			a.visitInsn(Opcodes.DUP);
		}
		int slot = 0;
		for (Type t : args) {
			a.visitVarInsn(t.getOpcode(Opcodes.ILOAD), slot);
			slot += t.getSize();
		}
		a.visitMethodInsn(isStatic ? Opcodes.INVOKESTATIC : Opcodes.INVOKESPECIAL, cn.name, impl.getName(), impl.getDesc(), isInterface());
		a.visitInsn(ret.getOpcode(Opcodes.IRETURN));
		a.visitMaxs(0, 0);
		a.visitEnd();
		accessors.add(a);
		return new Handle(Opcodes.H_INVOKESTATIC, cn.name, a.name, desc, isInterface());
	}

	private AbstractInsnNode lambda(InvokeDynamicInsnNode indy) {
		String name = cn.name + "$$Lambda$" + next++;
		Type[] captured = Type.getArgumentTypes(indy.desc);
		Type iface = Type.getReturnType(indy.desc);
		Type sam = (Type)indy.bsmArgs[0], instantiated = (Type)indy.bsmArgs[2];
		Handle impl = accessible((Handle)indy.bsmArgs[1]);

		Set<String> interfaces = new LinkedHashSet<>();
		interfaces.add(iface.getInternalName());
		Set<String> descs = new LinkedHashSet<>();
		descs.add(sam.getDescriptor());
		if (indy.bsm.getName().equals("altMetafactory")) {
			int at = 3, flags = (Integer)indy.bsmArgs[at++];
			if ((flags & FLAG_SERIALIZABLE) != 0)
				interfaces.add("java/io/Serializable");
			if ((flags & FLAG_MARKERS) != 0)
				for (int n = (Integer)indy.bsmArgs[at++]; n > 0; n--)
					interfaces.add(((Type)indy.bsmArgs[at++]).getInternalName());
			if ((flags & FLAG_BRIDGES) != 0)
				for (int n = (Integer)indy.bsmArgs[at++]; n > 0; n--)
					descs.add(((Type)indy.bsmArgs[at++]).getDescriptor());
		}

		ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
		cw.visit(Opcodes.V1_8, Opcodes.ACC_FINAL | Opcodes.ACC_SUPER | Opcodes.ACC_SYNTHETIC, name, null, "java/lang/Object",
		         interfaces.toArray(new String[0]));
		for (int i = 0; i < captured.length; i++)
			cw.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "f" + i, captured[i].getDescriptor(), null, null).visitEnd();
		String init = Type.getMethodDescriptor(Type.VOID_TYPE, captured);
		MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PRIVATE, "<init>", init, null, null);
		mv.visitCode();
		mv.visitVarInsn(Opcodes.ALOAD, 0);
		mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
		int slot = 1;
		for (int i = 0; i < captured.length; i++) {
			mv.visitVarInsn(Opcodes.ALOAD, 0);
			mv.visitVarInsn(captured[i].getOpcode(Opcodes.ILOAD), slot);
			mv.visitFieldInsn(Opcodes.PUTFIELD, name, "f" + i, captured[i].getDescriptor());
			slot += captured[i].getSize();
		}
		mv.visitInsn(Opcodes.RETURN);
		mv.visitMaxs(0, 0);
		mv.visitEnd();
		AbstractInsnNode use;
		if (captured.length == 0) { // one object for all
			cw.visitField(Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "INSTANCE", iface.getDescriptor(), null, null).visitEnd();
			mv = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
			mv.visitCode();
			mv.visitTypeInsn(Opcodes.NEW, name);
			mv.visitInsn(Opcodes.DUP);
			mv.visitMethodInsn(Opcodes.INVOKESPECIAL, name, "<init>", "()V", false);
			mv.visitFieldInsn(Opcodes.PUTSTATIC, name, "INSTANCE", iface.getDescriptor());
			mv.visitInsn(Opcodes.RETURN);
			use = new FieldInsnNode(Opcodes.GETSTATIC, name, "INSTANCE", iface.getDescriptor());
		} else { // what it captures is on the stack already
			mv = cw.visitMethod(Opcodes.ACC_STATIC, "create", indy.desc, null, null);
			mv.visitCode();
			mv.visitTypeInsn(Opcodes.NEW, name);
			mv.visitInsn(Opcodes.DUP);
			slot = 0;
			for (Type t : captured) {
				mv.visitVarInsn(t.getOpcode(Opcodes.ILOAD), slot);
				slot += t.getSize();
			}
			mv.visitMethodInsn(Opcodes.INVOKESPECIAL, name, "<init>", init, false);
			mv.visitInsn(Opcodes.ARETURN);
			use = new MethodInsnNode(Opcodes.INVOKESTATIC, name, "create", indy.desc, false);
		}
		mv.visitMaxs(0, 0);
		mv.visitEnd();
		for (String desc : descs)
			call(cw, name, indy.name, desc, instantiated, captured, impl);
		cw.visitEnd();
		classes.put(name, cw.toByteArray());
		return use;
	}

	/** the interface's method: calls impl with what was captured and then its own arguments */
	private static void call(ClassWriter cw, String name, String samName, String samDesc, Type instantiated, Type[] captured, Handle impl) {
		MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, samName, samDesc, null, null);
		mv.visitCode();
		Type owner = Type.getObjectType(impl.getOwner());
		boolean isNew = impl.getTag() == Opcodes.H_NEWINVOKESPECIAL;
		List<Type> params = new ArrayList<>();
		if (impl.getTag() != Opcodes.H_INVOKESTATIC && !isNew)
			params.add(owner);
		params.addAll(List.of(Type.getArgumentTypes(impl.getDesc())));
		if (isNew) {
			mv.visitTypeInsn(Opcodes.NEW, impl.getOwner());
			mv.visitInsn(Opcodes.DUP);
		}
		int p = 0;
		for (int i = 0; i < captured.length; i++) {
			mv.visitVarInsn(Opcodes.ALOAD, 0);
			mv.visitFieldInsn(Opcodes.GETFIELD, name, "f" + i, captured[i].getDescriptor());
			adapt(mv, captured[i], params.get(p++));
		}
		Type[] args = Type.getArgumentTypes(samDesc), real = instantiated.getArgumentTypes();
		int slot = 1;
		for (int i = 0; i < args.length; i++) {
			mv.visitVarInsn(args[i].getOpcode(Opcodes.ILOAD), slot);
			slot += args[i].getSize();
			adapt(mv, args[i], real[i]);
			adapt(mv, real[i], params.get(p++));
		}
		if (p != params.size())
			throw new IllegalStateException(name + ": " + impl + " takes " + params.size() + " values, not " + p);
		int op;
		switch (impl.getTag()) {
			case Opcodes.H_INVOKESTATIC:
				op = Opcodes.INVOKESTATIC;
				break;
			case Opcodes.H_INVOKEINTERFACE:
				op = Opcodes.INVOKEINTERFACE;
				break;
			case Opcodes.H_INVOKEVIRTUAL:
				op = Opcodes.INVOKEVIRTUAL;
				break;
			case Opcodes.H_NEWINVOKESPECIAL:
				op = Opcodes.INVOKESPECIAL;
				break;
			default:
				throw new IllegalStateException(name + ": cannot call " + impl);
		}
		mv.visitMethodInsn(op, impl.getOwner(), impl.getName(), impl.getDesc(), impl.isInterface());
		Type result = isNew ? owner : Type.getReturnType(impl.getDesc()), wanted = Type.getReturnType(samDesc);
		if (wanted == Type.VOID_TYPE) {
			if (result != Type.VOID_TYPE)
				mv.visitInsn(result.getSize() == 2 ? Opcodes.POP2 : Opcodes.POP);
		} else {
			adapt(mv, result, instantiated.getReturnType());
			adapt(mv, instantiated.getReturnType(), wanted);
		}
		mv.visitInsn(wanted.getOpcode(Opcodes.IRETURN));
		mv.visitMaxs(0, 0);
		mv.visitEnd();
	}

	private static boolean isPrimitive(Type t) {
		return t.getSort() < Type.ARRAY;
	}

	/** the conversions LambdaMetafactory allows: casts, boxing, unboxing and widening */
	private static void adapt(MethodVisitor mv, Type from, Type to) {
		if (from.equals(to))
			return;
		if (isPrimitive(from) && isPrimitive(to)) {
			widen(mv, from, to);
		} else if (isPrimitive(from)) {
			Type box = box(from);
			mv.visitMethodInsn(Opcodes.INVOKESTATIC, box.getInternalName(), "valueOf", Type.getMethodDescriptor(box, from), false);
		} else if (isPrimitive(to)) {
			Type value = unboxed(from);
			if (value == null) { // Object, Number, Comparable ...
				value = to;
				mv.visitTypeInsn(Opcodes.CHECKCAST, box(to).getInternalName());
			}
			mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, box(value).getInternalName(), value.getClassName() + "Value",
			                   Type.getMethodDescriptor(value), false);
			widen(mv, value, to);
		} else if (!to.getInternalName().equals("java/lang/Object")) {
			mv.visitTypeInsn(Opcodes.CHECKCAST, to.getInternalName());
		}
	}

	private static void widen(MethodVisitor mv, Type from, Type to) {
		boolean isInt = from.getSort() < Type.INT; // boolean, char, byte, short are ints on the stack
		int source = isInt ? Type.INT : from.getSort(), target = to.getSort() < Type.INT ? Type.INT : to.getSort();
		if (source == target)
			return;
		// INT, FLOAT, LONG, DOUBLE in the order of Type's sorts
		int[][] ops = {
			{0, Opcodes.I2F, Opcodes.I2L, Opcodes.I2D},
			{0, 0, 0, Opcodes.F2D},
			{0, Opcodes.L2F, 0, Opcodes.L2D},
		};
		int op = source <= Type.LONG ? ops[source - Type.INT][target - Type.INT] : 0;
		if (op == 0)
			throw new IllegalStateException("no widening from " + from + " to " + to);
		mv.visitInsn(op);
	}

	private static final Type[] PRIMITIVES = {Type.BOOLEAN_TYPE, Type.CHAR_TYPE, Type.BYTE_TYPE, Type.SHORT_TYPE,
	                                          Type.INT_TYPE, Type.FLOAT_TYPE, Type.LONG_TYPE, Type.DOUBLE_TYPE};
	private static final String[] BOXES = {"Boolean", "Character", "Byte", "Short", "Integer", "Float", "Long", "Double"};

	private static Type box(Type primitive) {
		return Type.getObjectType("java/lang/" + BOXES[primitive.getSort() - Type.BOOLEAN]);
	}

	private static Type unboxed(Type box) {
		for (int i = 0; i < BOXES.length; i++)
			if (box.getInternalName().equals("java/lang/" + BOXES[i]))
				return PRIMITIVES[i];
		return null;
	}
}
