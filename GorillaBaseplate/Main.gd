extends Node3D

# Minimal movement test: white platform, two white hand dots, no arms or scenery.
const PLATE_SIZE: float = 80.0
const HAND_DOT_RADIUS: float = 0.04
const HAND_CONTACT_HEIGHT: float = 0.42
const MAX_HAND_STEP: float = 0.45
const MAX_HAND_PUSH_PER_FRAME: float = 0.16
const MAX_HAND_SPEED: float = 4.0
const STICK_DEADZONE: float = 0.18
const STICK_WALK_SPEED: float = 2.8
const STICK_ACCELERATION: float = 8.0
const COAST_DECELERATION: float = 4.5

@onready var xr_origin: XROrigin3D = $XROrigin3D
@onready var head: XRCamera3D = $XROrigin3D/XRCamera3D
@onready var left_hand: XRController3D = $XROrigin3D/LeftHand
@onready var right_hand: XRController3D = $XROrigin3D/RightHand

var _last_local_positions: Dictionary = {}
var _last_global_positions: Dictionary = {}
var _horizontal_velocity: Vector3 = Vector3.ZERO
var _left_dot: MeshInstance3D
var _right_dot: MeshInstance3D
var _xr_ready: bool = false


func _ready() -> void:
	_build_world()
	_left_dot = _make_hand_dot(left_hand)
	_right_dot = _make_hand_dot(right_hand)

	# Stage reference space makes y=0 line up with the physical play-area floor.
	var xr_interface: XRInterface = XRServer.find_interface("OpenXR")
	if xr_interface != null:
		if not xr_interface.is_initialized():
			xr_interface.initialize()
		if xr_interface.is_initialized():
			get_viewport().use_xr = true
			_xr_ready = true


func _physics_process(delta: float) -> void:
	_left_dot.visible = left_hand.get_is_active()
	_right_dot.visible = right_hand.get_is_active()

	if not _xr_ready:
		return

	var total_push := Vector3.ZERO
	var planted_hands: int = 0

	for hand: XRController3D in [left_hand, right_hand]:
		var key: int = hand.get_instance_id()
		if not hand.get_is_active():
			_last_local_positions.erase(key)
			_last_global_positions.erase(key)
			continue

		var local_pos: Vector3 = hand.position
		var world_pos: Vector3 = hand.global_position

		if _last_local_positions.has(key) and _last_global_positions.has(key):
			var previous_local: Vector3 = _last_local_positions[key]
			var previous_world: Vector3 = _last_global_positions[key]
			var hand_delta: Vector3 = local_pos - previous_local
			var near_floor_now: bool = world_pos.y >= -0.20 and world_pos.y <= HAND_CONTACT_HEIGHT
			var was_near_floor: bool = previous_world.y >= -0.30 and previous_world.y <= HAND_CONTACT_HEIGHT + 0.30

			# When a hand is low, push the player opposite to the hand's horizontal sweep.
			if near_floor_now and was_near_floor and hand_delta.length() <= MAX_HAND_STEP:
				var horizontal_delta := Vector3(hand_delta.x, 0.0, hand_delta.z)
				if horizontal_delta.length() > 0.002:
					total_push -= horizontal_delta
					planted_hands += 1

		_last_local_positions[key] = local_pos
		_last_global_positions[key] = world_pos

	if planted_hands > 0:
		var push: Vector3 = (total_push / float(planted_hands)).limit_length(MAX_HAND_PUSH_PER_FRAME)
		xr_origin.position.x += push.x
		xr_origin.position.z += push.z
		_horizontal_velocity = (push / maxf(delta, 0.001)).limit_length(MAX_HAND_SPEED)
	else:
		# Smooth thumbstick walking is a backup while arm-push contact is tuned.
		var stick: Vector2 = left_hand.get_vector2("primary")
		if stick.length() < STICK_DEADZONE:
			stick = Vector2.ZERO

		if stick != Vector2.ZERO:
			var forward: Vector3 = -head.global_basis.z
			forward.y = 0.0
			forward = forward.normalized()
			var right: Vector3 = head.global_basis.x
			right.y = 0.0
			right = right.normalized()
			var move_direction: Vector3 = right * stick.x + forward * (-stick.y)
			if move_direction.length() > 1.0:
				move_direction = move_direction.normalized()
			var target_velocity: Vector3 = move_direction * STICK_WALK_SPEED
			_horizontal_velocity = _horizontal_velocity.move_toward(target_velocity, STICK_ACCELERATION * delta)
		else:
			_horizontal_velocity = _horizontal_velocity.move_toward(Vector3.ZERO, COAST_DECELERATION * delta)

		xr_origin.position.x += _horizontal_velocity.x * delta
		xr_origin.position.z += _horizontal_velocity.z * delta

	# The tracked camera supplies head height; the origin itself remains at floor level.
	xr_origin.position.y = 0.0

	# Invisible safety bounds around the large plate.
	var half_plate: float = PLATE_SIZE * 0.5 - 2.0
	if absf(xr_origin.position.x) > half_plate or absf(xr_origin.position.z) > half_plate:
		xr_origin.position.x = 0.0
		xr_origin.position.z = 0.0
		_horizontal_velocity = Vector3.ZERO
		_last_local_positions.clear()
		_last_global_positions.clear()


func _build_world() -> void:
	var world_environment := WorldEnvironment.new()
	var environment := Environment.new()
	environment.background_mode = Environment.BG_COLOR
	environment.background_color = Color(0.025, 0.025, 0.03)
	environment.ambient_light_source = Environment.AMBIENT_SOURCE_COLOR
	environment.ambient_light_color = Color(1.0, 1.0, 1.0)
	environment.ambient_light_energy = 1.0
	world_environment.environment = environment
	add_child(world_environment)

	var sunlight := DirectionalLight3D.new()
	sunlight.rotation_degrees = Vector3(-48.0, -25.0, 0.0)
	sunlight.light_energy = 1.2
	sunlight.shadow_enabled = false
	add_child(sunlight)

	var plate := StaticBody3D.new()
	plate.name = "WhiteBaseplate"
	add_child(plate)

	var floor_mesh := BoxMesh.new()
	floor_mesh.size = Vector3(PLATE_SIZE, 0.20, PLATE_SIZE)
	var floor_material := StandardMaterial3D.new()
	floor_material.albedo_color = Color(1.0, 1.0, 1.0)
	floor_material.roughness = 1.0
	floor_material.emission_enabled = true
	floor_material.emission = Color(0.35, 0.35, 0.35)
	floor_material.emission_energy_multiplier = 0.25

	var floor_visual := MeshInstance3D.new()
	floor_visual.name = "FloorVisual"
	floor_visual.mesh = floor_mesh
	floor_visual.material_override = floor_material
	floor_visual.position.y = -0.10
	plate.add_child(floor_visual)

	var floor_shape := BoxShape3D.new()
	floor_shape.size = floor_mesh.size
	var collision := CollisionShape3D.new()
	collision.shape = floor_shape
	collision.position.y = -0.10
	plate.add_child(collision)


func _make_hand_dot(hand: XRController3D) -> MeshInstance3D:
	var dot_mesh := SphereMesh.new()
	dot_mesh.radius = HAND_DOT_RADIUS
	dot_mesh.height = HAND_DOT_RADIUS * 2.0

	var dot_material := StandardMaterial3D.new()
	dot_material.albedo_color = Color.WHITE
	dot_material.roughness = 0.35
	dot_material.emission_enabled = true
	dot_material.emission = Color.WHITE
	dot_material.emission_energy_multiplier = 0.45

	var dot := MeshInstance3D.new()
	dot.name = "WhiteHandDot"
	dot.mesh = dot_mesh
	dot.material_override = dot_material
	dot.position = Vector3(0.0, 0.0, -0.06)
	dot.visible = false
	hand.add_child(dot)
	return dot
