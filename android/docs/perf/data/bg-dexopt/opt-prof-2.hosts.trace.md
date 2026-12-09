trace window: 5385 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      51.0     0.63     7.68
animation                                                74      23.7     0.32     7.22
AndroidOwner:measureAndLayout                           126      21.7     0.17     0.37
traversal                                                81      15.4     0.19     0.64
draw-VRI[MainActivity]                                   81      14.8     0.18     0.63
input                                                    81      11.4     0.14     0.22
VRI[MainActivity]                                        81      11.2     0.14     0.22
Record View#draw()                                       81      10.5     0.13     0.57
compose:lazy:prefetch:measure                            46       9.8     0.21     0.37
AndroidOwner:draw                                        81       9.6     0.12     0.55
compose:lazy:prefetch:execute:urgent                     18       9.6     0.53     0.71
compose:lazy:prefetch:compose                            46       8.9     0.19     0.29
TextStringSimpleNode::measure                           104       8.6     0.08     0.24
Compose:recompose                                        46       6.9     0.15     0.22

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     472.2     5.83     7.00
Drawing  0.00  0.00 #.00 #.00                            81     465.5     5.75     6.91
eglSwapBuffersWithDamageKHR                              81     431.9     5.33     6.53
egl::Surface::swapWithDamage                             81     431.4     5.33     6.52
WindowSurfaceVk::swapImpl                                81     431.1     5.32     6.52
WindowSurfaceVk::present                                 81     430.9     5.32     6.52
QueuePresentKHR                                          81     425.4     5.25     6.46
flush commands                                           81      21.4     0.26     0.40
~GraphicBuffer                                           81      14.7     0.18     0.30
freeBuffer                                               81      14.6     0.18     0.30
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      12.1     0.07     0.18
queueBuffer                                             162       9.0     0.06     0.15
ContextVk::flushAndSubmitCommands                       162       5.8     0.04     0.12
Renderer::flushRenderPassCommands                       162       4.1     0.03     0.09
